package app.mightymorphing.extension.joey;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.UriMatcher;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;
import java.util.Locale;

/**
 * Official WhatsApp Android animated sticker ContentProvider.
 *
 * <p>Contract matches {@code WhatsApp/stickers}:
 * <ul>
 *   <li>{@code content://<pkg>.whatsappstickers/metadata} — all non-empty packs</li>
 *   <li>{@code content://<pkg>.whatsappstickers/metadata/<packId>} — single pack</li>
 *   <li>{@code content://<pkg>.whatsappstickers/stickers/<packId>} — 3..30 sticker rows</li>
 *   <li>{@code content://<pkg>.whatsappstickers/stickers_asset/<packId>/<fileName>} — WebP/PNG asset</li>
 * </ul>
 */
@SuppressWarnings("unused")
public final class WhatsAppStickerProvider extends ContentProvider {
    static final String AUTHORITY_SUFFIX = ".whatsappstickers";

    static final int CODE_METADATA = 1;
    static final int CODE_METADATA_SINGLE = 2;
    static final int CODE_STICKERS = 3;
    static final int CODE_STICKERS_ASSET = 4;

    static final String[] METADATA_COLUMNS = {
            "sticker_pack_identifier",
            "sticker_pack_name",
            "sticker_pack_publisher",
            "sticker_pack_icon",
            "android_play_store_link",
            "ios_app_download_link",
            "sticker_pack_publisher_email",
            "sticker_pack_publisher_website",
            "sticker_pack_privacy_policy_website",
            "sticker_pack_license_agreement_website",
            "image_data_version",
            "avoid_cache",
            "animated_sticker_pack",
    };

    static final String[] STICKER_COLUMNS = {
            "sticker_file_name",
            "sticker_emoji",
            "sticker_accessibility_text",
    };

    private static final Object MATCHER_LOCK = new Object();
    private static volatile String sMatcherAuthority;
    private static volatile UriMatcher sMatcher;

    public static String authorityOf(Context context) {
        String pkg = context != null ? context.getPackageName() : null;
        if (pkg == null || pkg.isEmpty()) pkg = "o.o.joey";
        return pkg + AUTHORITY_SUFFIX;
    }

    private static UriMatcher matcherFor(String authority) {
        UriMatcher local = sMatcher;
        if (local != null && authority.equals(sMatcherAuthority)) {
            return local;
        }
        synchronized (MATCHER_LOCK) {
            if (sMatcher != null && authority.equals(sMatcherAuthority)) {
                return sMatcher;
            }
            UriMatcher matcher = new UriMatcher(UriMatcher.NO_MATCH);
            matcher.addURI(authority, "metadata", CODE_METADATA);
            matcher.addURI(authority, "metadata/*", CODE_METADATA_SINGLE);
            matcher.addURI(authority, "stickers/*", CODE_STICKERS);
            matcher.addURI(authority, "stickers_asset/*/*", CODE_STICKERS_ASSET);
            sMatcherAuthority = authority;
            sMatcher = matcher;
            return matcher;
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        Context context = getContext();
        if (context == null || uri == null) return null;
        Context appCtx = context.getApplicationContext();
        String authority = authorityOf(appCtx);
        int match = matcherFor(authority).match(uri);
        ContentResolver resolver = appCtx.getContentResolver();

        switch (match) {
            case CODE_METADATA: {
                MatrixCursor cursor = new MatrixCursor(METADATA_COLUMNS);
                List<WhatsAppStickers.PackInfo> packs = WhatsAppStickers.queryPacks(appCtx);
                for (WhatsAppStickers.PackInfo pack : packs) {
                    if (pack.stickers.isEmpty()) continue;
                    addMetadataRow(cursor, pack);
                }
                if (resolver != null) cursor.setNotificationUri(resolver, uri);
                return cursor;
            }
            case CODE_METADATA_SINGLE: {
                MatrixCursor cursor = new MatrixCursor(METADATA_COLUMNS);
                String packId = uri.getLastPathSegment();
                if (WhatsAppStickers.isSafeAssetSegment(packId)) {
                    WhatsAppStickers.PackInfo pack = WhatsAppStickers.queryPackById(appCtx, packId);
                    if (pack != null && !pack.stickers.isEmpty()) {
                        addMetadataRow(cursor, pack);
                    }
                }
                if (resolver != null) cursor.setNotificationUri(resolver, uri);
                return cursor;
            }
            case CODE_STICKERS: {
                MatrixCursor cursor = new MatrixCursor(STICKER_COLUMNS);
                String packId = uri.getLastPathSegment();
                if (WhatsAppStickers.isSafeAssetSegment(packId)) {
                    List<String> files = WhatsAppStickers.queryDisplayedStickerFiles(appCtx, packId);
                    for (String fileName : files) {
                        cursor.addRow(new Object[]{
                                fileName,
                                "\uD83D\uDE00,\uD83D\uDD25",
                                "Animated sticker",
                        });
                    }
                }
                if (resolver != null) cursor.setNotificationUri(resolver, uri);
                return cursor;
            }
            default:
                throw new IllegalArgumentException("Unknown WhatsApp sticker URI: " + uri);
        }
    }

    private static void addMetadataRow(MatrixCursor cursor, WhatsAppStickers.PackInfo pack) {
        cursor.addRow(new Object[]{
                pack.id,
                pack.name,
                "Joey for Reddit",
                WhatsAppStickers.TRAY_FILE_NAME,
                "",
                "",
                "",
                "",
                "",
                "",
                String.valueOf(Math.max(1, pack.version)),
                Integer.valueOf(0), // avoid_cache (WhatsApp calls cursor.getShort())
                Integer.valueOf(1), // animated_sticker_pack (WhatsApp calls cursor.getShort())
        });
    }

    @Override
    public AssetFileDescriptor openAssetFile(Uri uri, String mode) throws FileNotFoundException {
        Context context = getContext();
        if (context == null || uri == null) {
            throw new FileNotFoundException("Sticker provider context unavailable");
        }
        Context appCtx = context.getApplicationContext();
        String authority = authorityOf(appCtx);
        if (matcherFor(authority).match(uri) != CODE_STICKERS_ASSET) {
            throw new FileNotFoundException("Unsupported asset URI: " + uri);
        }
        List<String> segments = uri.getPathSegments();
        if (segments == null || segments.size() != 3) {
            throw new FileNotFoundException("Malformed asset URI: " + uri);
        }
        String packId = segments.get(1);
        String fileName = segments.get(2);
        if (!WhatsAppStickers.isSafeAssetSegment(packId) || !WhatsAppStickers.isSafeAssetSegment(fileName)) {
            throw new FileNotFoundException("Invalid sticker asset path");
        }
        if (TextUtils.isEmpty(mode) || !mode.toLowerCase(Locale.US).startsWith("r")) {
            throw new FileNotFoundException("Read-only sticker asset");
        }
        File file = WhatsAppStickers.resolvePackAssetFile(appCtx, packId, fileName);
        if (file == null || !file.isFile() || file.length() <= 0L) {
            throw new FileNotFoundException("Sticker asset not found: " + packId + "/" + fileName);
        }
        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        return new AssetFileDescriptor(pfd, 0L, file.length());
    }

    @Override
    public String getType(Uri uri) {
        Context context = getContext();
        if (context == null || uri == null) return null;
        String authority = authorityOf(context.getApplicationContext());
        switch (matcherFor(authority).match(uri)) {
            case CODE_METADATA:
                return "vnd.android.cursor.dir/vnd." + authority + ".metadata";
            case CODE_METADATA_SINGLE:
                return "vnd.android.cursor.item/vnd." + authority + ".metadata";
            case CODE_STICKERS:
                return "vnd.android.cursor.dir/vnd." + authority + ".stickers";
            case CODE_STICKERS_ASSET: {
                String last = uri.getLastPathSegment();
                if (last != null && last.toLowerCase(Locale.US).endsWith(".png")) {
                    return "image/png";
                }
                return "image/webp";
            }
            default:
                return null;
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only sticker provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only sticker provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only sticker provider");
    }
}
