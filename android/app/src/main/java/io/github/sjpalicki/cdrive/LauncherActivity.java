// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

// The application library: lists the DOS applications, lets the user add and
// edit them, and starts DOSBox. On first start, it asks for the user's CDrive
// folder (see DosboxFolder).
public class LauncherActivity extends AppCompatActivity {

    private static final String TAG = LogTags.CDRIVE;

    private static final String PREFS = "launcher";
    private static final String PREF_RESOURCES_VERSION = "resources_version";

    // Saved instance state keys so an open editor survives process death during SAF pickers
    private static final String STATE_EDITING_JSON = "editing_json";
    private static final String STATE_EDITING_IS_NEW = "editing_is_new";

    // The bundled resources, and where DOSBox looks for them
    // ($XDG_DATA_HOME/dosbox-staging, see src/platform/android/android.cpp)
    private static final String RESOURCES_ASSET_DIR = "resources";
    private static final String RESOURCES_DIR = "data/dosbox-staging";

    // Copies of the application's config files for DOSBox to read, in the
    // cache folder
    private static final String RUN_DIR = "run";
    private static final String CONFIG_COPY_NAME_FORMAT = "%02d-%s";
    private static final String CONFIG_LABEL_FORMAT = "%d. %s";
    private static final String FALLBACK_CONFIG_NAME = "config.conf";

    private static final String ICON_EXTENSION = ".ico";
    private static final String[] ICON_MIME_TYPES = {"image/*", StorageNames.BINARY_MIME_TYPE};
    private static final String[] ANY_MIME_TYPE = {"*/*"};

    private static final String[] ICON_SCAN_COLUMNS = {
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,
    };
    private static final int ICON_COL_ID = 0;
    private static final int ICON_COL_NAME = 1;
    private static final int ICON_COL_MIME = 2;

    // Sent by DosboxActivity to close the app after DOSBox has shut down
    static final String EXTRA_QUIT = "quit";

    private enum LaunchStatus { OK, CONFIG_MISSING, PROFILE_MISSING }

    private BackgroundRunner background;
    private IconLoader iconLoader;
    private final Map<String, String> displayNameCache = new HashMap<>();

    private GameLibrary library;
    private GameAdapter adapter;
    private View setupView;
    private View emptyView;
    private RecyclerView listView;
    private ExtendedFloatingActionButton addButton;

    // The entry being added or edited, its panel, dialog, and a monotonic session token
    private GameEntry editing;
    private boolean editingIsNew = false;
    private View editorView;
    private AlertDialog editorDialog;
    private int editorSessionId = 0;
    private boolean isLaunching = false;

    private ActivityResultLauncher<Uri> pickRootFolder;
    private ActivityResultLauncher<Uri> pickAppFolder;
    private ActivityResultLauncher<String[]> pickIcon;
    private ActivityResultLauncher<String[]> pickConfigs;
    private ActivityResultLauncher<String[]> pickControllerProfile;
    private ActivityResultLauncher<Intent> openSettings;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeSettings.apply(this);
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        if (getIntent().getBooleanExtra(EXTRA_QUIT, false)) {
            finishAndRemoveTask();
            return;
        }
        setContentView(R.layout.activity_launcher);

        library = new GameLibrary(this);

        final MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_settings) {
                openSettings.launch(new Intent(this, SettingsActivity.class));
                return true;
            }
            return false;
        });

        background = new BackgroundRunner(findViewById(R.id.progress));
        iconLoader = new IconLoader(this);
        setupView = findViewById(R.id.setup_view);
        emptyView = findViewById(R.id.empty_view);
        listView = findViewById(R.id.game_list);
        addButton = findViewById(R.id.add_button);
        ThemeSettings.enableEdgeToEdge(this, findViewById(R.id.app_bar), listView, addButton);

        adapter = new GameAdapter();
        listView.setLayoutManager(new LinearLayoutManager(this));
        listView.setAdapter(adapter);

        addButton.setOnClickListener(v -> showEditor(null, true));
        findViewById(R.id.choose_root_button).setOnClickListener(v -> pickRootFolder.launch(null));

        registerPickers();
        updateViews();

        if (savedInstanceState != null) {
            restoreEditorState(savedInstanceState);
        }

        background.run(this::extractResourcesIfNeeded);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (editing != null && editorDialog != null && editorDialog.isShowing()) {
            if (editorView != null) {
                final TextInputEditText nameInput = editorView.findViewById(R.id.name_input);
                if (nameInput != null) {
                    editing.name = String.valueOf(nameInput.getText()).trim();
                }
            }
            try {
                outState.putString(STATE_EDITING_JSON, editing.toJson().toString());
                outState.putBoolean(STATE_EDITING_IS_NEW, editingIsNew);
            } catch (JSONException e) {
                Log.w(TAG, "Cannot save editor state", e);
            }
        }
    }

    private void restoreEditorState(Bundle savedInstanceState) {
        final String jsonText = savedInstanceState.getString(STATE_EDITING_JSON);
        if (jsonText == null) {
            return;
        }
        try {
            final GameEntry restored = GameEntry.fromJson(new JSONObject(jsonText));
            final boolean isNew = savedInstanceState.getBoolean(STATE_EDITING_IS_NEW, true);
            showEditor(restored, isNew);
        } catch (JSONException e) {
            Log.w(TAG, "Cannot restore editor state", e);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra(EXTRA_QUIT, false)) {
            finishAndRemoveTask();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        isLaunching = false;
        if (library == null) {
            return;
        }
        // The CDrive folder can change in the settings
        updateViews();
        // Brings changes DOSBox made to its config files back to the
        // user's folder
        background.run(() -> ConfigSync.sync(this));
    }

    @Override
    protected void onDestroy() {
        if (editorDialog != null && editorDialog.isShowing()) {
            editorDialog.dismiss();
        }
        if (background != null) {
            background.shutdown();
        }
        if (iconLoader != null) {
            iconLoader.shutdown();
        }
        super.onDestroy();
    }

    // Handheld controller shortcuts on the main library screen:
    // Y = New application, Start = Settings, X = Edit focused application
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (event.getRepeatCount() == 0 && (editorDialog == null || !editorDialog.isShowing())) {
            final boolean hasRoot = DosboxFolder.get(this) != null;
            if (keyCode == KeyEvent.KEYCODE_BUTTON_START) {
                openSettings.launch(new Intent(this, SettingsActivity.class));
                return true;
            }
            if (hasRoot && keyCode == KeyEvent.KEYCODE_BUTTON_Y) {
                showEditor(null, true);
                return true;
            }
            if (hasRoot && keyCode == KeyEvent.KEYCODE_BUTTON_X) {
                final GameEntry focused = focusedGame();
                if (focused != null) {
                    showEditor(focused, false);
                    return true;
                }
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private GameEntry focusedGame() {
        final View focused = listView.getFocusedChild();
        if (focused == null) {
            return null;
        }
        final int pos = listView.getChildAdapterPosition(focused);
        if (pos == RecyclerView.NO_POSITION || pos >= adapter.getCurrentList().size()) {
            return null;
        }
        return adapter.getCurrentList().get(pos);
    }

    private void registerPickers() {
        pickRootFolder = registerForActivityResult(
                new ActivityResultContracts.OpenDocumentTree(), this::onRootFolderPicked);
        pickAppFolder = registerForActivityResult(
                new ActivityResultContracts.OpenDocumentTree(), this::onAppFolderPicked);
        pickIcon = registerForActivityResult(
                new ActivityResultContracts.OpenDocument() {
                    @Override
                    public Intent createIntent(Context context, String[] input) {
                        return withInitialUri(super.createIntent(context, input),
                                              editingFolderOrDefault(DosboxFolder.getApplicationsUri(context)));
                    }
                }, this::onIconPicked);
        pickConfigs = registerForActivityResult(
                new ActivityResultContracts.OpenMultipleDocuments() {
                    @Override
                    public Intent createIntent(Context context, String[] input) {
                        return withInitialUri(super.createIntent(context, input),
                                              editingFolderOrDefault(DosboxFolder.getConfigUri(context)));
                    }
                }, this::onConfigsPicked);
        pickControllerProfile = registerForActivityResult(
                new ActivityResultContracts.OpenDocument() {
                    @Override
                    public Intent createIntent(Context context, String[] input) {
                        final Uri configUri = DosboxFolder.getConfigUri(context);
                        final Uri initial = (configUri != null)
                                ? configUri
                                : editingFolderOrDefault(null);
                        return withInitialUri(super.createIntent(context, input), initial);
                    }
                }, this::onControllerProfilePicked);
        openSettings = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    final Intent data = result.getData();
                    if (data != null) {
                        onSettingsAction(data.getStringExtra(SettingsActivity.EXTRA_ACTION));
                    }
                });
    }

    private Uri editingFolderOrDefault(Uri fallback) {
        if (editing != null && editing.folderUri != null && !editing.folderUri.isEmpty()) {
            final Uri tree = Uri.parse(editing.folderUri);
            try {
                return DocumentsContract.buildDocumentUriUsingTree(
                        tree, DocumentsContract.getTreeDocumentId(tree));
            } catch (IllegalArgumentException ignored) {
                return tree;
            }
        }
        return fallback;
    }

    private static Intent withInitialUri(Intent intent, Uri initialUri) {
        if (initialUri != null) {
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialUri);
        }
        return intent;
    }

    private void updateViews() {
        final boolean hasRoot = DosboxFolder.get(this) != null;
        final List<GameEntry> snapshot = new ArrayList<>();
        for (GameEntry game : library.getGames()) {
            snapshot.add(game.copy());
        }
        final boolean isEmpty = snapshot.isEmpty();
        setupView.setVisibility(hasRoot ? View.GONE : View.VISIBLE);
        emptyView.setVisibility(hasRoot && isEmpty ? View.VISIBLE : View.GONE);
        listView.setVisibility(hasRoot && !isEmpty ? View.VISIBLE : View.GONE);
        addButton.setVisibility(hasRoot ? View.VISIBLE : View.GONE);
        adapter.submitList(snapshot);
    }

    private void showMessage(int messageId) {
        Snackbar.make(findViewById(R.id.root_layout), messageId, Snackbar.LENGTH_LONG)
                .setAnchorView(addButton.getVisibility() == View.VISIBLE ? addButton : null)
                .show();
    }

    // The CDrive folder

    private void onRootFolderPicked(Uri treeUri) {
        if (treeUri == null) {
            return;
        }
        if (!StorageNames.isSupported(treeUri)) {
            showMessage(R.string.unsupported_folder);
            return;
        }
        background.run(() -> DosboxFolder.setUp(this, treeUri), success -> {
            if (!Boolean.TRUE.equals(success)) {
                showMessage(R.string.root_setup_failed);
            }
            updateViews();
        });
    }

    private void onSettingsAction(String action) {
        if (SettingsActivity.ACTION_RUN_PROMPT.equals(action)) {
            run(null);
        } else if (SettingsActivity.ACTION_RUN_MAPPER.equals(action)) {
            run(null, new DosboxArguments().startMapper());
        } else if (SettingsActivity.ACTION_QUIT.equals(action)) {
            finishAndRemoveTask();
        }
    }

    // Running

    private void run(GameEntry game) {
        run(game, new DosboxArguments());
    }

    private void run(GameEntry game, DosboxArguments arguments) {
        if (isLaunching) {
            return;
        }
        isLaunching = true;

        final List<String> roots = new ArrayList<>();
        if (game != null) {
            roots.add(game.folderUri);
            arguments.mountAsDriveC(SafBridge.rootPath(roots.size() - 1));
        }
        // Screenshots and recordings go to the Captures folder in the CDrive
        // folder, like the "capture" folder next to DOSBox on the desktop
        final Uri dosboxRoot = DosboxFolder.get(this);
        if (dosboxRoot != null) {
            roots.add(dosboxRoot.toString());
            arguments.set("capture_dir",
                          SafBridge.rootPath(roots.size() - 1) + "/" + DosboxFolder.CAPTURES);
        }

        background.run(() -> {
            extractResourcesIfNeeded();
            DosboxFolder.ensureConfigSubfolders(this);
            ConfigSync.sync(this);
            if (!prepareControllerProfile(game)) {
                return LaunchStatus.PROFILE_MISSING;
            }
            if (game != null && !copyConfigs(game, arguments)) {
                return LaunchStatus.CONFIG_MISSING;
            }
            return LaunchStatus.OK;
        }, status -> {
            if (status != LaunchStatus.OK) {
                isLaunching = false;
                showMessage(status == LaunchStatus.PROFILE_MISSING
                        ? R.string.controller_profile_missing
                        : R.string.config_missing);
                return;
            }
            final Intent intent = new Intent(this, DosboxActivity.class);
            intent.putExtra(DosboxActivity.EXTRA_ARGUMENTS, arguments.toArray());
            intent.putExtra(DosboxActivity.EXTRA_SAF_ROOTS, roots.toArray(new String[0]));
            if (game != null) {
                intent.putExtra(DosboxActivity.EXTRA_GAME_NAME, game.name);
                if (game.controllerProfileUri != null && !game.controllerProfileUri.isEmpty()) {
                    intent.putExtra(DosboxActivity.EXTRA_CONTROLLER_PROFILE_URI,
                                    game.controllerProfileUri);
                }
            }
            startActivity(intent);
        });
    }

    private boolean prepareControllerProfile(GameEntry game) {
        ControllerBindings.clearActive(this);
        if (game == null || game.controllerProfileUri == null
                || game.controllerProfileUri.isEmpty()) {
            return true;
        }
        final Uri uri = Uri.parse(game.controllerProfileUri);
        try (InputStream stream = getContentResolver().openInputStream(uri)) {
            if (stream == null) {
                return false;
            }
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                final ControllerBindings profile = ControllerBindings.read(reader);
                if (profile == null) {
                    return false;
                }
                profile.saveActive(this);
                return true;
            }
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Cannot read controller profile " + uri, e);
            return false;
        }
    }

    // DOSBox reads config files by path, so copies of the application's
    // configs are passed to it, in order
    private boolean copyConfigs(GameEntry game, DosboxArguments arguments) {
        final File runDir = new File(getCacheDir(), RUN_DIR);
        IoUtils.clearDirectory(runDir);
        if (!runDir.isDirectory() && !runDir.mkdirs()) {
            return false;
        }
        for (int i = 0; i < game.configUris.size(); ++i) {
            final Uri uri = Uri.parse(game.configUris.get(i));
            final String safeName = sanitizeConfigFilename(queryDisplayName(uri));
            final File target = new File(runDir, String.format(
                    Locale.ROOT, CONFIG_COPY_NAME_FORMAT, i, safeName));
            try {
                IoUtils.copyToFileAtomically(
                        () -> getContentResolver().openInputStream(uri), target);
            } catch (IOException | SecurityException e) {
                Log.e(TAG, "Cannot read config " + uri, e);
                return false;
            }
            arguments.conf(target.getPath());
        }
        return true;
    }

    // Strips path separators and unsafe characters so SAF document IDs like
    // "primary:CDrive/foo.conf" can never turn into nested or invalid cache paths
    static String sanitizeConfigFilename(String rawName) {
        if (rawName == null || rawName.isEmpty()) {
            return FALLBACK_CONFIG_NAME;
        }
        final int lastSlash = Math.max(rawName.lastIndexOf('/'), rawName.lastIndexOf('\\'));
        final int lastColon = rawName.lastIndexOf(':');
        final int start = Math.max(lastSlash, lastColon) + 1;
        final String base = rawName.substring(start).trim();
        final StringBuilder safe = new StringBuilder(base.length());
        for (int i = 0; i < base.length(); ++i) {
            final char c = base.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '_') {
                safe.append(c);
            } else {
                safe.append('_');
            }
        }
        final String result = safe.toString();
        if (result.isEmpty() || result.equals(".") || result.equals("..")) {
            return FALLBACK_CONFIG_NAME;
        }
        return result;
    }

    // The list

    private static final DiffUtil.ItemCallback<GameEntry> GAME_DIFF =
            new DiffUtil.ItemCallback<GameEntry>() {
                @Override
                public boolean areItemsTheSame(GameEntry oldItem, GameEntry newItem) {
                    return Objects.equals(oldItem.id, newItem.id);
                }

                @Override
                public boolean areContentsTheSame(GameEntry oldItem, GameEntry newItem) {
                    return Objects.equals(oldItem.name, newItem.name)
                            && Objects.equals(oldItem.folderUri, newItem.folderUri)
                            && Objects.equals(oldItem.iconUri, newItem.iconUri)
                            && Objects.equals(oldItem.controllerProfileUri,
                                              newItem.controllerProfileUri)
                            && Objects.equals(oldItem.configUris, newItem.configUris);
                }
            };

    private class GameAdapter extends ListAdapter<GameEntry, GameAdapter.Holder> {
        GameAdapter() {
            super(GAME_DIFF);
        }

        class Holder extends RecyclerView.ViewHolder {
            final ImageView icon;
            final TextView name;
            final TextView path;
            final MaterialButton edit;
            final MaterialButton play;

            Holder(View view) {
                super(view);
                icon = view.findViewById(R.id.game_icon);
                name = view.findViewById(R.id.game_name);
                path = view.findViewById(R.id.game_path);
                edit = view.findViewById(R.id.edit_button);
                play = view.findViewById(R.id.play_button);
            }
        }

        @Override
        public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext())
                                      .inflate(R.layout.item_game, parent, false));
        }

        @Override
        public void onBindViewHolder(Holder holder, int position) {
            final GameEntry game = getItem(position);
            setIcon(holder.icon, game.iconUri);
            holder.name.setText(game.name);
            holder.path.setText(describeFolder(game.folderUri));
            holder.edit.setOnClickListener(v -> showEditor(game, false));
            holder.play.setOnClickListener(v -> run(game));
            holder.itemView.setOnClickListener(v -> run(game));
        }
    }

    private String describeFolder(String folderUri) {
        if (folderUri == null || folderUri.isEmpty()) {
            return getString(R.string.no_folder_chosen);
        }
        return StorageNames.describeTree(this, Uri.parse(folderUri));
    }

    private void setIcon(ImageView view, String iconUri) {
        iconLoader.load(view, iconUri, R.drawable.ic_default_app);
    }

    // The add and edit panel

    private void showEditor(GameEntry game, boolean isNew) {
        editing = (game == null) ? new GameEntry() : game.copy();
        editingIsNew = isNew;
        final int sessionId = ++editorSessionId;

        editorView = LayoutInflater.from(this).inflate(R.layout.dialog_edit_game, null);
        final TextInputLayout nameLayout = editorView.findViewById(R.id.name_layout);
        final TextInputEditText nameInput = editorView.findViewById(R.id.name_input);
        nameInput.setText(editing.name);
        nameInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                nameLayout.setError(null);
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });

        editorView.findViewById(R.id.path_button).setOnClickListener(v -> {
            editing.name = String.valueOf(nameInput.getText()).trim();
            pickAppFolder.launch(DosboxFolder.getApplicationsUri(this));
        });
        editorView.findViewById(R.id.icon_button).setOnClickListener(
                v -> pickIcon.launch(ICON_MIME_TYPES));
        editorView.findViewById(R.id.icon_clear_button).setOnClickListener(v -> {
            editing.iconUri = "";
            refreshEditor();
        });
        editorView.findViewById(R.id.config_button).setOnClickListener(
                v -> pickConfigs.launch(ANY_MIME_TYPE));
        editorView.findViewById(R.id.controller_profile_button).setOnClickListener(
                v -> pickControllerProfile.launch(ANY_MIME_TYPE));
        editorView.findViewById(R.id.controller_profile_clear_button).setOnClickListener(v -> {
            editing.controllerProfileUri = "";
            refreshEditor();
        });
        refreshEditor();

        final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(isNew ? R.string.add_game : R.string.edit_game)
                .setView(editorView)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(android.R.string.cancel, null);
        if (!isNew) {
            builder.setNeutralButton(R.string.delete, null);
        }
        final AlertDialog dialog = builder.create();
        editorDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (editorSessionId == sessionId) {
                editorView = null;
                editing = null;
                editorDialog = null;
            }
        });
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                editing.name = String.valueOf(nameInput.getText()).trim();
                final TextView pathText = editorView.findViewById(R.id.path_text);
                if (editing.name.isEmpty() || editing.folderUri.isEmpty()) {
                    nameLayout.setError(editing.name.isEmpty()
                            ? getString(R.string.missing_name) : null);
                    pathText.setError(editing.folderUri.isEmpty()
                            ? getString(R.string.missing_folder) : null);
                    return;
                }
                library.put(editing);
                updateViews();
                background.run(() -> DosboxFolder.releaseUnusedPermissions(this));
                dialog.dismiss();
            });
            if (!isNew) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(
                        v -> confirmDelete(editing, dialog));
            }
        });
        dialog.show();
    }

    private void confirmDelete(GameEntry entry, AlertDialog parentDialog) {
        final String displayName = entry.name.isEmpty()
                ? getString(R.string.edit_game)
                : entry.name;
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.delete_game_title)
                .setMessage(getString(R.string.delete_game_message, displayName))
                .setPositiveButton(R.string.delete, (d, w) -> {
                    library.remove(entry);
                    updateViews();
                    background.run(() -> DosboxFolder.releaseUnusedPermissions(this));
                    parentDialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void refreshEditor() {
        if (editorView == null || editing == null) {
            return;
        }
        final TextView pathText = editorView.findViewById(R.id.path_text);
        pathText.setText(describeFolder(editing.folderUri));
        if (!editing.folderUri.isEmpty()) {
            pathText.setError(null);
        }

        final Set<String> unresolvedUris = new LinkedHashSet<>();

        final boolean hasIcon = !editing.iconUri.isEmpty();
        setIcon(editorView.findViewById(R.id.icon_preview), editing.iconUri);
        ((TextView) editorView.findViewById(R.id.icon_text)).setText(
                hasIcon ? cachedDisplayName(editing.iconUri, unresolvedUris)
                        : getString(R.string.no_icon_chosen));
        editorView.findViewById(R.id.icon_clear_button)
                .setVisibility(hasIcon ? View.VISIBLE : View.GONE);

        final boolean hasProfile = editing.controllerProfileUri != null
                && !editing.controllerProfileUri.isEmpty();
        ((TextView) editorView.findViewById(R.id.controller_profile_text)).setText(
                hasProfile ? cachedDisplayName(editing.controllerProfileUri, unresolvedUris)
                           : getString(R.string.controller_profile_global));
        editorView.findViewById(R.id.controller_profile_clear_button)
                .setVisibility(hasProfile ? View.VISIBLE : View.GONE);

        final LinearLayout configList = editorView.findViewById(R.id.config_list);
        configList.removeAllViews();
        final int configCount = editing.configUris.size();
        for (int i = 0; i < configCount; ++i) {
            final int index = i;
            final String config = editing.configUris.get(i);
            final View row = LayoutInflater.from(this).inflate(R.layout.item_config, configList,
                                                               false);
            final String label = cachedDisplayName(config, unresolvedUris);
            ((TextView) row.findViewById(R.id.config_name)).setText(
                    String.format(Locale.ROOT, CONFIG_LABEL_FORMAT, i + 1, label));

            final View moveUp = row.findViewById(R.id.move_up_button);
            moveUp.setEnabled(index > 0);
            moveUp.setOnClickListener(v -> {
                if (index > 0) {
                    Collections.swap(editing.configUris, index, index - 1);
                    refreshEditor();
                }
            });

            final View moveDown = row.findViewById(R.id.move_down_button);
            moveDown.setEnabled(index < configCount - 1);
            moveDown.setOnClickListener(v -> {
                if (index < editing.configUris.size() - 1) {
                    Collections.swap(editing.configUris, index, index + 1);
                    refreshEditor();
                }
            });

            row.findViewById(R.id.remove_button).setOnClickListener(v -> {
                editing.configUris.remove(index);
                refreshEditor();
            });
            configList.addView(row);
        }

        if (!unresolvedUris.isEmpty()) {
            final int sessionId = editorSessionId;
            background.run(() -> {
                final Map<String, String> resolved = new HashMap<>();
                for (String uriStr : unresolvedUris) {
                    resolved.put(uriStr, queryDisplayName(Uri.parse(uriStr)));
                }
                return resolved;
            }, resolved -> {
                if (resolved == null || resolved.isEmpty()) {
                    return;
                }
                displayNameCache.putAll(resolved);
                if (editorSessionId == sessionId && editorView != null && editing != null) {
                    refreshEditor();
                }
            });
        }
    }

    private String cachedDisplayName(String uriString, Set<String> unresolvedOut) {
        final String cached = displayNameCache.get(uriString);
        if (cached != null) {
            return cached;
        }
        unresolvedOut.add(uriString);
        return fallbackDisplayName(Uri.parse(uriString));
    }

    private static String fallbackDisplayName(Uri uri) {
        final String segment = uri.getLastPathSegment();
        if (segment == null || segment.isEmpty()) {
            return uri.toString();
        }
        return StorageNames.lastPathComponent(segment);
    }

    private void onAppFolderPicked(Uri treeUri) {
        if (treeUri == null || editing == null) {
            return;
        }
        if (!StorageNames.isSupported(treeUri)) {
            showMessage(R.string.unsupported_folder);
            return;
        }
        DosboxFolder.keepAccess(this, treeUri);
        editing.folderUri = treeUri.toString();

        if (editing.name.isEmpty()) {
            editing.name = StorageNames.lastPathComponent(
                    DocumentsContract.getTreeDocumentId(treeUri));
            if (editorView != null) {
                ((TextInputEditText) editorView.findViewById(R.id.name_input))
                        .setText(editing.name);
            }
        }
        if (editing.iconUri.isEmpty()) {
            final int sessionId = editorSessionId;
            final GameEntry target = editing;
            background.run(() -> findIcon(treeUri), icon -> {
                if (editorSessionId != sessionId || editing != target
                        || !target.iconUri.isEmpty()) {
                    return;
                }
                if (icon != null && !icon.isEmpty()) {
                    target.iconUri = icon;
                    refreshEditor();
                }
            });
        }
        refreshEditor();
    }

    // Uses the first .ico file in the folder as the default icon (single bulk SAF query)
    private String findIcon(Uri treeUri) {
        final String treeDocId = DocumentsContract.getTreeDocumentId(treeUri);
        final Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, treeDocId);
        try (Cursor cursor = getContentResolver().query(
                childrenUri, ICON_SCAN_COLUMNS, null, null, null)) {
            if (cursor == null) {
                return "";
            }
            while (cursor.moveToNext()) {
                final String mime = cursor.getString(ICON_COL_MIME);
                if (Document.MIME_TYPE_DIR.equals(mime)) {
                    continue;
                }
                final String name = cursor.getString(ICON_COL_NAME);
                final String docId = cursor.getString(ICON_COL_ID);
                if (docId != null && name != null
                        && name.toLowerCase(Locale.ROOT).endsWith(ICON_EXTENSION)) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId).toString();
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Cannot scan folder for icons: " + treeUri, e);
        }
        return "";
    }

    private void onIconPicked(Uri uri) {
        if (uri == null || editing == null) {
            return;
        }
        DosboxFolder.keepAccess(this, uri);
        editing.iconUri = uri.toString();
        refreshEditor();
    }

    private void onControllerProfilePicked(Uri uri) {
        if (uri == null || editing == null) {
            return;
        }
        DosboxFolder.keepAccess(this, uri);
        editing.controllerProfileUri = uri.toString();
        refreshEditor();
    }

    // Adds the picked configs after the existing ones, skipping duplicates
    private void onConfigsPicked(List<Uri> uris) {
        if (uris == null || editing == null) {
            return;
        }
        boolean skippedDuplicate = false;
        for (Uri uri : uris) {
            final String uriString = uri.toString();
            if (editing.configUris.contains(uriString)) {
                skippedDuplicate = true;
                continue;
            }
            DosboxFolder.keepAccess(this, uri);
            editing.configUris.add(uriString);
        }
        if (skippedDuplicate) {
            showMessage(R.string.config_already_added);
        }
        refreshEditor();
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(
                uri, new String[] {Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                final String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) {
                    return name;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Cannot read the name of " + uri + ": " + e);
        }
        return fallbackDisplayName(uri);
    }

    // Resources

    // Copies the bundled resources (fonts, keyboard layouts, shaders, etc.)
    // to where DOSBox looks for them; only after the app is installed or
    // updated.
    private synchronized void extractResourcesIfNeeded() {
        final SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        final long version;
        try {
            final PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            version = info.lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return;
        }
        if (prefs.getLong(PREF_RESOURCES_VERSION, 0) == version) {
            return;
        }
        final File target = new File(getFilesDir(), RESOURCES_DIR);
        try {
            copyAssetDir(getAssets(), RESOURCES_ASSET_DIR, target);
            prefs.edit().putLong(PREF_RESOURCES_VERSION, version).apply();
        } catch (IOException e) {
            Log.e(TAG, "Failed to extract resources", e);
        }
    }

    private static void copyAssetDir(AssetManager assets, String assetPath, File target)
            throws IOException {
        final String[] children = assets.list(assetPath);
        if (children == null || children.length == 0) {
            IoUtils.copyToFileAtomically(() -> assets.open(assetPath), target);
            return;
        }
        if (!target.isDirectory() && !target.mkdirs()) {
            throw new IOException("Cannot create " + target);
        }
        for (String child : children) {
            copyAssetDir(assets, assetPath + "/" + child, new File(target, child));
        }
    }
}
