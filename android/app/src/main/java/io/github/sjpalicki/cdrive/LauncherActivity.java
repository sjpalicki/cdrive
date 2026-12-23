// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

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
import android.util.Log;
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
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

// The application library: lists the DOS applications, lets the user add and
// edit them, and starts DOSBox. On first start, it asks for the user's CDrive
// folder (see DosboxFolder).
public class LauncherActivity extends AppCompatActivity {

    private static final String TAG = LogTags.DOSBOX;

    private static final String PREFS = "launcher";
    private static final String PREF_RESOURCES_VERSION = "resources_version";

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

    private BackgroundRunner background;
    private IconLoader iconLoader;
    private final Map<String, String> displayNameCache = new HashMap<>();

    private GameLibrary library;
    private GameAdapter adapter;
    private View setupView;
    private View emptyView;
    private RecyclerView listView;
    private ExtendedFloatingActionButton addButton;

    // The entry being added or edited, its panel, and a monotonic session token
    private GameEntry editing;
    private View editorView;
    private int editorSessionId = 0;
    private boolean isLaunching = false;

    private ActivityResultLauncher<Uri> pickRootFolder;
    private ActivityResultLauncher<Uri> pickAppFolder;
    private ActivityResultLauncher<String[]> pickIcon;
    private ActivityResultLauncher<String[]> pickConfigs;
    private ActivityResultLauncher<Intent> openSettings;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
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

        adapter = new GameAdapter();
        listView.setLayoutManager(new LinearLayoutManager(this));
        listView.setAdapter(adapter);

        addButton.setOnClickListener(v -> showEditor(null));
        findViewById(R.id.choose_root_button).setOnClickListener(v -> pickRootFolder.launch(null));

        registerPickers();
        updateViews();

        background.run(this::extractResourcesIfNeeded);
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
        if (background != null) {
            background.shutdown();
        }
        if (iconLoader != null) {
            iconLoader.shutdown();
        }
        super.onDestroy();
    }

    private void registerPickers() {
        pickRootFolder = registerForActivityResult(
                new ActivityResultContracts.OpenDocumentTree(), this::onRootFolderPicked);
        pickAppFolder = registerForActivityResult(
                new ActivityResultContracts.OpenDocumentTree(), this::onAppFolderPicked);
        pickIcon = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(), this::onIconPicked);
        pickConfigs = registerForActivityResult(
                new ActivityResultContracts.OpenMultipleDocuments(), this::onConfigsPicked);
        openSettings = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    final Intent data = result.getData();
                    if (data != null) {
                        onSettingsAction(data.getStringExtra(SettingsActivity.EXTRA_ACTION));
                    }
                });
    }

    private void updateViews() {
        final boolean hasRoot = DosboxFolder.get(this) != null;
        final boolean isEmpty = library.getGames().isEmpty();
        setupView.setVisibility(hasRoot ? View.GONE : View.VISIBLE);
        emptyView.setVisibility(hasRoot && isEmpty ? View.VISIBLE : View.GONE);
        listView.setVisibility(hasRoot && !isEmpty ? View.VISIBLE : View.GONE);
        addButton.setVisibility(hasRoot ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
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
            return (game == null) || copyConfigs(game, arguments);
        }, success -> {
            if (!Boolean.TRUE.equals(success)) {
                isLaunching = false;
                showMessage(R.string.config_missing);
                return;
            }
            final Intent intent = new Intent(this, DosboxActivity.class);
            intent.putExtra(DosboxActivity.EXTRA_ARGUMENTS, arguments.toArray());
            intent.putExtra(DosboxActivity.EXTRA_SAF_ROOTS, roots.toArray(new String[0]));
            startActivity(intent);
        });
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

    private class GameAdapter extends RecyclerView.Adapter<GameAdapter.Holder> {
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
            final GameEntry game = library.getGames().get(position);
            setIcon(holder.icon, game.iconUri);
            holder.name.setText(game.name);
            holder.path.setText(describeFolder(game.folderUri));
            holder.edit.setOnClickListener(v -> showEditor(game));
            holder.play.setOnClickListener(v -> run(game));
            holder.itemView.setOnClickListener(v -> run(game));
        }

        @Override
        public int getItemCount() {
            return library.getGames().size();
        }
    }

    private String describeFolder(String folderUri) {
        if (folderUri == null || folderUri.isEmpty()) {
            return getString(R.string.no_folder_chosen);
        }
        return StorageNames.describeTree(this, Uri.parse(folderUri));
    }

    private void setIcon(ImageView view, String iconUri) {
        iconLoader.load(view, iconUri, R.mipmap.ic_launcher);
    }

    // The add and edit panel

    private void showEditor(GameEntry game) {
        final boolean isNew = (game == null);
        editing = isNew ? new GameEntry() : game.copy();
        final int sessionId = ++editorSessionId;

        editorView = LayoutInflater.from(this).inflate(R.layout.dialog_edit_game, null);
        final TextInputEditText nameInput = editorView.findViewById(R.id.name_input);
        nameInput.setText(editing.name);

        editorView.findViewById(R.id.path_button).setOnClickListener(v -> {
            editing.name = String.valueOf(nameInput.getText()).trim();
            pickAppFolder.launch(DosboxFolder.getApplicationsUri(this));
        });
        editorView.findViewById(R.id.icon_button).setOnClickListener(
                v -> pickIcon.launch(ICON_MIME_TYPES));
        editorView.findViewById(R.id.config_button).setOnClickListener(
                v -> pickConfigs.launch(ANY_MIME_TYPE));
        refreshEditor();

        final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(isNew ? R.string.add_game : R.string.edit_game)
                .setView(editorView)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(android.R.string.cancel, null);
        if (!isNew) {
            builder.setNeutralButton(R.string.delete, (d, w) -> {
                library.remove(editing);
                updateViews();
                background.run(() -> DosboxFolder.releaseUnusedPermissions(this));
            });
        }
        final AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            if (editorSessionId == sessionId) {
                editorView = null;
                editing = null;
            }
        });
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    editing.name = String.valueOf(nameInput.getText()).trim();
                    if (editing.name.isEmpty() || editing.folderUri.isEmpty()) {
                        nameInput.setError(editing.name.isEmpty()
                                ? getString(R.string.missing_name) : null);
                        if (editing.folderUri.isEmpty()) {
                            ((TextView) editorView.findViewById(R.id.path_text))
                                    .setError(getString(R.string.missing_folder));
                        }
                        return;
                    }
                    library.put(editing);
                    updateViews();
                    background.run(() -> DosboxFolder.releaseUnusedPermissions(this));
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private void refreshEditor() {
        if (editorView == null || editing == null) {
            return;
        }
        ((TextView) editorView.findViewById(R.id.path_text)).setText(
                describeFolder(editing.folderUri));

        final Set<String> unresolvedUris = new LinkedHashSet<>();

        setIcon(editorView.findViewById(R.id.icon_preview), editing.iconUri);
        ((TextView) editorView.findViewById(R.id.icon_text)).setText(
                editing.iconUri.isEmpty() ? getString(R.string.no_icon_chosen)
                                          : cachedDisplayName(editing.iconUri, unresolvedUris));

        final LinearLayout configList = editorView.findViewById(R.id.config_list);
        configList.removeAllViews();
        for (int i = 0; i < editing.configUris.size(); ++i) {
            final String config = editing.configUris.get(i);
            final View row = LayoutInflater.from(this).inflate(R.layout.item_config, configList,
                                                               false);
            final String label = cachedDisplayName(config, unresolvedUris);
            ((TextView) row.findViewById(R.id.config_name)).setText(
                    String.format(Locale.ROOT, CONFIG_LABEL_FORMAT, i + 1, label));
            row.findViewById(R.id.remove_button).setOnClickListener(v -> {
                editing.configUris.remove(config);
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
            ((TextInputEditText) editorView.findViewById(R.id.name_input)).setText(editing.name);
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

    // Adds the picked configs after the existing ones
    private void onConfigsPicked(List<Uri> uris) {
        if (uris == null || editing == null) {
            return;
        }
        for (Uri uri : uris) {
            DosboxFolder.keepAccess(this, uri);
            editing.configUris.add(uri.toString());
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
