/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.providers.telephony;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.UriMatcher;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteQueryBuilder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Telephony;
import android.text.TextUtils;
import android.util.Log;

import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.telephony.protobuf.ByteString;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * This class provides the ability to query segmented carrier privileges which are stored in a
 * SQLite database, backed by a protobuf file.
 */
public class CarrierPrivilegesProvider extends ContentProvider {

    private static final boolean VDBG = false; // STOPSHIP if true
    private static final String TAG = CarrierPrivilegesProvider.class.getSimpleName();

    private static final String DATABASE_NAME = "carrierPrivileges.db";
    private static final int DATABASE_VERSION = 1;

    private static final String ASSETS_PB_FILE = "carrier_privileges.pb";
    private static final String VERSION_KEY = "version";
    private static final String PREF_FILE = CarrierPrivilegesProvider.class.getSimpleName();
    private static final String OTA_UPDATED_PB_PATH = "misc/carrier_privileges/" + ASSETS_PB_FILE;

    // For testing purposes only.
    private static final String OVERRIDE_PB_PATH =
            "/data/user_de/0/com.android.providers.telephony/files/carrier_privileges_test.pb";

    private static final UriMatcher sUriMatcher = new UriMatcher(UriMatcher.NO_MATCH);

    private static final int URL_ALL = 1;
    private static final int URL_UPDATE_FROM_PB = 2;
    private static final int URL_GET_VERSION = 3;

    public static final String AUTHORITY = Telephony.CarrierPrivileges.AUTHORITY;
    public static final String CARRIER_PRIVILEGES_TABLE = "carrier_privileges";

    private static final List<String> UNIQUE_FIELDS =
            Arrays.asList(
                    Telephony.CarrierPrivileges.COLUMN_CARRIER_ID,
                    Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME,
                    Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH);

    private final Object mLock = new Object();
    private boolean mDbInitialized = false;

    private CarrierPrivilegesDatabaseHelper mDbHelper;

    @VisibleForTesting
    public static String getStringForTableCreation(String tableName) {
        return "CREATE TABLE "
                + tableName
                + "(_id INTEGER PRIMARY KEY,"
                + Telephony.CarrierPrivileges.COLUMN_CARRIER_ID
                + " INTEGER NOT NULL,"
                + Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME
                + " TEXT NOT NULL,"
                + Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH
                + " BLOB NOT NULL,"
                + Telephony.CarrierPrivileges.COLUMN_ALLOWED_SEGMENTS
                + " TEXT NOT NULL,"
                + "UNIQUE ("
                + TextUtils.join(", ", UNIQUE_FIELDS)
                + "));";
    }

    static {
        sUriMatcher.addURI(AUTHORITY, "all", URL_ALL);
        sUriMatcher.addURI(AUTHORITY, "update_db", URL_UPDATE_FROM_PB);
        sUriMatcher.addURI(AUTHORITY, "get_version", URL_GET_VERSION);
    }

    @Override
    public boolean onCreate() {
        Log.d(TAG, "onCreate");
        mDbHelper = new CarrierPrivilegesDatabaseHelper(getContext());
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Cursor query(
            Uri uri,
            String[] projectionIn,
            String selection,
            String[] selectionArgs,
            String sortOrder) {
        if (VDBG) {
            Log.d(TAG, "query: uri=" + uri);
        }

        checkReadPermission();
        ensureDbInitialized();

        final int match = sUriMatcher.match(uri);
        switch (match) {
            case URL_GET_VERSION -> {
                final MatrixCursor cursor = new MatrixCursor(new String[] {VERSION_KEY});
                cursor.addRow(new Object[] {getAppliedVersion()});
                return cursor;
            }
            case URL_ALL -> {
                SQLiteQueryBuilder qb = new SQLiteQueryBuilder();
                qb.setTables(CARRIER_PRIVILEGES_TABLE);
                SQLiteDatabase db = getReadableDatabase();
                return qb.query(db, projectionIn, selection, selectionArgs, null, null, sortOrder);
            }
            default -> throw new IllegalArgumentException("Unknown URI: " + uri);
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Insert is not supported");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Delete is not supported");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        checkWritePermission();
        final int match = sUriMatcher.match(uri);
        switch (match) {
            case URL_UPDATE_FROM_PB -> {
                return updateDatabaseFromPb(getWritableDatabase());
            }
            default -> throw new IllegalArgumentException("Cannot update URL: " + uri);
        }
    }

    private void ensureDbInitialized() {
        synchronized (mLock) {
            if (!mDbInitialized) {
                updateDatabaseFromPb(getWritableDatabase());
            }
        }
    }

    SQLiteDatabase getReadableDatabase() {
        return mDbHelper.getReadableDatabase();
    }

    SQLiteDatabase getWritableDatabase() {
        return mDbHelper.getWritableDatabase();
    }

    private class CarrierPrivilegesDatabaseHelper extends SQLiteOpenHelper {
        private CarrierPrivilegesDatabaseHelper(Context context) {
            super(context, DATABASE_NAME, null, DATABASE_VERSION);
            setWriteAheadLoggingEnabled(false);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL(getStringForTableCreation(CARRIER_PRIVILEGES_TABLE));
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < DATABASE_VERSION) {
                db.execSQL("DROP TABLE IF EXISTS " + CARRIER_PRIVILEGES_TABLE + ";");
                onCreate(db);
                setAppliedVersion(0);
                updateDatabaseFromPb(db);
            }
        }
    }

    private int updateDatabaseFromPb(SQLiteDatabase db) {
        synchronized (mLock) {
            mDbInitialized = true;
            Log.d(TAG, "update database from pb file");
            int rows = 0;
            CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig config = getUpdateConfig();
            if (config == null) return rows;

            try {
                db.beginTransaction();
                db.delete(CARRIER_PRIVILEGES_TABLE, null, null);

                for (CarrierPrivilegesProto.CarrierAssignment assignment :
                        config.getAssignmentsList()) {
                    if (!assignment.hasCarrierId() || assignment.getRulesCount() == 0) continue;

                    for (CarrierPrivilegesProto.AppPrivilegeRule rule : assignment.getRulesList()) {
                        if (rule.getCertificateHashCount() == 0
                                || rule.getAllowedSegmentsCount() == 0
                                || rule.getPackageName().isEmpty()) continue;

                        String segmentsStr =
                                "["
                                        + rule.getAllowedSegmentsList().stream()
                                                .map(segment -> String.valueOf(segment.getNumber()))
                                                .collect(Collectors.joining(","))
                                        + "]";

                        for (ByteString certHash : rule.getCertificateHashList()) {
                            if (certHash.isEmpty()) continue;
                            ContentValues cv = new ContentValues();
                            cv.put(
                                    Telephony.CarrierPrivileges.COLUMN_CARRIER_ID,
                                    assignment.getCarrierId());
                            cv.put(
                                    Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME,
                                    rule.getPackageName());
                            cv.put(
                                    Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH,
                                    certHash.toByteArray());
                            cv.put(
                                    Telephony.CarrierPrivileges.COLUMN_ALLOWED_SEGMENTS,
                                    segmentsStr);

                            // Ignore rows that are a duplicate entry for the same app.
                            if (db.insertWithOnConflict(
                                            CARRIER_PRIVILEGES_TABLE,
                                            null,
                                            cv,
                                            SQLiteDatabase.CONFLICT_IGNORE)
                                    > 0) {
                                rows++;
                            }
                        }
                    }
                }

                Log.d(TAG, "update database from pb. inserted rows = " + rows);
                if (rows > 0) {
                    getContext()
                            .getContentResolver()
                            .notifyChange(Uri.parse("content://" + AUTHORITY + "/all"), null);
                }
                setAppliedVersion(config.getVersion());
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            return rows;
        }
    }

    @VisibleForTesting
    protected CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig getUpdateConfig() {
        int version = getAppliedVersion();
        CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig config = null;
        CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig assets = null;
        CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig ota = null;
        File testFile = new File(OVERRIDE_PB_PATH);

        try (InputStream is =
                (Build.IS_DEBUGGABLE && testFile.exists())
                        ? new FileInputStream(testFile)
                        : getContext().getAssets().open(ASSETS_PB_FILE)) {
            assets = CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig.parseFrom(is);
        } catch (IOException ex) {
            Log.e(TAG, "read config from assets pb failure: " + ex);
        }

        File otaFile = new File(Environment.getDataDirectory(), OTA_UPDATED_PB_PATH);
        if (otaFile.exists()) {
            try (InputStream is = new FileInputStream(otaFile)) {
                ota = CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig.parseFrom(is);
            } catch (IOException ex) {
                Log.e(TAG, "read carrier privileges config from ota pb failure: " + ex);
            }
        }

        if (assets != null && assets.getVersion() > version) {
            config = assets;
            version = assets.getVersion();
        }

        if (ota != null && ota.getVersion() > version) {
            config = ota;
            version = ota.getVersion();
        }

        Log.d(TAG, "latest version: " + version + " needs update: " + (config != null));
        return config;
    }

    private int getAppliedVersion() {
        final SharedPreferences sp =
                getContext().getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
        return sp.getInt(VERSION_KEY, -1);
    }

    private void setAppliedVersion(int version) {
        final SharedPreferences sp =
                getContext().getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = sp.edit();
        editor.putInt(VERSION_KEY, version);
        editor.apply();
    }

    private void checkReadPermission() {
        int status =
                getContext()
                        .checkCallingOrSelfPermission(
                                "android.permission.READ_PRIVILEGED_PHONE_STATE");
        if (status == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        throw new SecurityException("No permission to read CarrierPrivileges provider");
    }

    private void checkWritePermission() {
        int status =
                getContext().checkCallingOrSelfPermission("android.permission.MODIFY_PHONE_STATE");
        if (status == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        throw new SecurityException("No permission to write CarrierPrivileges provider");
    }
}
