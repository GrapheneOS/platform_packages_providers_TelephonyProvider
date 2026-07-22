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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import android.content.ContentValues;
import android.content.SharedPreferences;
import android.content.SharedPreferences.Editor;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Handler;
import android.provider.Telephony;
import android.test.mock.MockContentResolver;
import android.test.mock.MockContext;
import android.util.Log;

import com.android.internal.telephony.protobuf.ByteString;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Tests for CarrierPrivilegesProvider. Uses CarrierPrivilegesProviderTestable to set up in-memory
 * database.
 */
@RunWith(JUnit4.class)
public class CarrierPrivilegesProviderTest {

    private static final String TAG = CarrierPrivilegesProviderTest.class.getSimpleName();

    private static final int TEST_CARRIER_ID = 1;
    private static final String TEST_PACKAGE_NAME = "com.test.app";
    private static final byte[] TEST_CERT_HASH = new byte[] {1, 2, 3};
    private static final String TEST_ALLOWED_SEGMENTS =
            "[10]"; // READ_PRIVILEGED_DEVICE_IDENTIFIERS

    private MockContextWithProvider mContext;
    private MockContentResolver mContentResolver;
    private CarrierPrivilegesProviderTestable mProviderTestable;
    private FakeContentObserver mContentObserver;
    private SharedPreferences mSharedPreferences = mock(SharedPreferences.class);
    private Editor mMockEditor = mock(Editor.class);

    private class FakeContentResolver extends MockContentResolver {
        @Override
        public void notifyChange(Uri uri, ContentObserver observer) {
            super.notifyChange(uri, observer);
            Log.d(TAG, "onChanged(uri=" + uri + ")" + observer);
            mContentObserver.dispatchChange(false, uri);
        }
    }

    private static class FakeContentObserver extends ContentObserver {
        private boolean changed = false;

        private FakeContentObserver(Handler handler) {
            super(handler);
        }

        @Override
        public void onChange(boolean selfChange) {
            changed = true;
        }
    }

    private class MockContextWithProvider extends MockContext {
        private final MockContentResolver mResolver;

        private MockContextWithProvider(CarrierPrivilegesProviderTestable provider) {
            mResolver = new FakeContentResolver();
            provider.initializeForTesting(this);
            mResolver.addProvider(CarrierPrivilegesProvider.AUTHORITY, provider);
        }

        @Override
        public MockContentResolver getContentResolver() {
            return mResolver;
        }

        @Override
        public Object getSystemService(String name) {
            Log.d(TAG, "getSystemService: returning null for " + name);
            return null;
        }

        @Override
        public int checkCallingOrSelfPermission(String permission) {
            return PackageManager.PERMISSION_GRANTED;
        }

        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            return mSharedPreferences;
        }
    }

    @Before
    public void setUp() throws Exception {
        doReturn(mMockEditor).when(mSharedPreferences).edit();
        mProviderTestable = new CarrierPrivilegesProviderTestable();
        mContext = new MockContextWithProvider(mProviderTestable);
        mContentResolver = mContext.getContentResolver();
        mContentObserver = new FakeContentObserver(null);
    }

    @After
    public void tearDown() throws Exception {
        mProviderTestable.closeDatabase();
    }

    @Test
    public void testInsertUnsupported() {
        try {
            ContentValues cv = new ContentValues();
            cv.put(Telephony.CarrierPrivileges.COLUMN_CARRIER_ID, TEST_CARRIER_ID);
            mContentResolver.insert(
                    Uri.parse("content://" + CarrierPrivilegesProvider.AUTHORITY + "/all"), cv);
            fail("insert should be unsupported");
        } catch (UnsupportedOperationException e) {
            // Expected
        }
    }

    @Test
    public void testDeleteUnsupported() {
        try {
            mContentResolver.delete(
                    Uri.parse("content://" + CarrierPrivilegesProvider.AUTHORITY + "/all"),
                    null,
                    null);
            fail("delete should be unsupported");
        } catch (UnsupportedOperationException e) {
            // Expected
        }
    }

    @Test
    public void testQuery() {
        // Insert data directly into the database to test query
        SQLiteDatabase db = mProviderTestable.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put(Telephony.CarrierPrivileges.COLUMN_CARRIER_ID, TEST_CARRIER_ID);
        cv.put(Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME, TEST_PACKAGE_NAME);
        cv.put(Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH, TEST_CERT_HASH);
        cv.put(Telephony.CarrierPrivileges.COLUMN_ALLOWED_SEGMENTS, TEST_ALLOWED_SEGMENTS);
        long rowId = db.insert(CarrierPrivilegesProvider.CARRIER_PRIVILEGES_TABLE, null, cv);
        assertTrue(rowId > 0);

        // Query via provider
        Uri uri = Uri.parse("content://" + CarrierPrivilegesProvider.AUTHORITY + "/all");
        Cursor cursor =
                mContentResolver.query(
                        uri,
                        null,
                        Telephony.CarrierPrivileges.COLUMN_CARRIER_ID + "=?",
                        new String[] {String.valueOf(TEST_CARRIER_ID)},
                        null);
        assertNotNull(cursor);
        assertEquals(1, cursor.getCount());
        assertTrue(cursor.moveToFirst());
        assertEquals(
                TEST_PACKAGE_NAME,
                cursor.getString(
                        cursor.getColumnIndex(Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME)));
        cursor.close();
    }

    @Test
    public void testGetVersion() {
        doReturn(5).when(mSharedPreferences).getInt(eq("version"), anyInt());
        Uri uri = Uri.parse("content://" + CarrierPrivilegesProvider.AUTHORITY + "/get_version");
        Cursor cursor = mContentResolver.query(uri, null, null, null, null);
        assertNotNull(cursor);
        assertTrue(cursor.moveToFirst());
        assertEquals(5, cursor.getInt(0));
        cursor.close();
    }

    @Test
    public void testUpdateDatabaseFromPb() throws Exception {
        // 1. Create a dummy protobuf config.
        CarrierPrivilegesProto.AllowedSegments allowedSegment1 =
                CarrierPrivilegesProto.AllowedSegments.READ_PRIVILEGED_DEVICE_IDENTIFIERS;
        CarrierPrivilegesProto.AllowedSegments allowedSegment2 =
                CarrierPrivilegesProto.AllowedSegments.READ_PRIVILEGED_IMS_STATE;
        CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig config =
                CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig.newBuilder()
                        .setVersion(10)
                        .addAssignments(
                                CarrierPrivilegesProto.CarrierAssignment.newBuilder()
                                        .setCarrierId(999)
                                        .addRules(
                                                CarrierPrivilegesProto.AppPrivilegeRule.newBuilder()
                                                        .setPackageName("com.mock.app")
                                                        .addCertificateHash(
                                                                ByteString.copyFrom(
                                                                        new byte[] {9, 9, 9}))
                                                        .addAllowedSegments(allowedSegment1)
                                                        .addAllowedSegments(allowedSegment2)
                                                        .build())
                                        .build())
                        .build();

        // 2. Inject mock config.
        mProviderTestable.setMockConfig(config);
        // Ensure getAppliedVersion() returns a lower version so the update triggers
        doReturn(5).when(mSharedPreferences).getInt(eq("version"), anyInt());

        // 3. Trigger the update
        Uri uri = Uri.parse("content://" + CarrierPrivilegesProvider.AUTHORITY + "/update_db");
        int rowsUpdated = mContentResolver.update(uri, null, null, null);

        assertEquals(1, rowsUpdated);

        // 4. Query the database to verify it was populated correctly
        Uri allUri = Uri.parse("content://" + CarrierPrivilegesProvider.AUTHORITY + "/all");
        Cursor cursor = mContentResolver.query(allUri, null, null, null, null);
        assertNotNull(cursor);
        assertEquals(1, cursor.getCount());

        assertTrue(cursor.moveToFirst());
        assertEquals(
                999,
                cursor.getInt(
                        cursor.getColumnIndex(Telephony.CarrierPrivileges.COLUMN_CARRIER_ID)));
        assertEquals(
                "com.mock.app",
                cursor.getString(
                        cursor.getColumnIndex(Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME)));
        assertEquals(
                "[1,2]",
                cursor.getString(
                        cursor.getColumnIndex(
                                Telephony.CarrierPrivileges.COLUMN_ALLOWED_SEGMENTS)));
        assertTrue(
                java.util.Arrays.equals(
                        new byte[] {9, 9, 9},
                        cursor.getBlob(
                                cursor.getColumnIndex(
                                        Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH))));
        assertTrue(mContentObserver.changed);

        cursor.close();
    }

    @Test
    public void testQueryByCarrierId() {
        SQLiteDatabase db = mProviderTestable.getWritableDatabase();

        // Row 1 - Matches Carrier ID 1
        ContentValues cv1 = new ContentValues();
        cv1.put(Telephony.CarrierPrivileges.COLUMN_CARRIER_ID, 1);
        cv1.put(Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME, "com.test.app1");
        cv1.put(Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH, new byte[] {1, 1, 1});
        cv1.put(Telephony.CarrierPrivileges.COLUMN_ALLOWED_SEGMENTS, "[10,11]");
        db.insert(CarrierPrivilegesProvider.CARRIER_PRIVILEGES_TABLE, null, cv1);

        // Row 2 - Matches Carrier ID 1
        ContentValues cv2 = new ContentValues();
        cv2.put(Telephony.CarrierPrivileges.COLUMN_CARRIER_ID, 1);
        cv2.put(Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME, "com.test.app2");
        cv2.put(Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH, new byte[] {2, 2, 2});
        cv2.put(Telephony.CarrierPrivileges.COLUMN_ALLOWED_SEGMENTS, "[12]");
        db.insert(CarrierPrivilegesProvider.CARRIER_PRIVILEGES_TABLE, null, cv2);

        // Row 3 - Does NOT match Carrier ID 1 (Carrier ID 2)
        ContentValues cv3 = new ContentValues();
        cv3.put(Telephony.CarrierPrivileges.COLUMN_CARRIER_ID, 2);
        cv3.put(Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME, "com.test.app3");
        cv3.put(Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH, new byte[] {3, 3, 3});
        cv3.put(Telephony.CarrierPrivileges.COLUMN_ALLOWED_SEGMENTS, "[13]");
        db.insert(CarrierPrivilegesProvider.CARRIER_PRIVILEGES_TABLE, null, cv3);

        // Query for Carrier ID 1, asking for specific columns
        Uri uri = Uri.parse("content://" + CarrierPrivilegesProvider.AUTHORITY + "/all");
        String[] projection = {
            Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME,
            Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH,
            Telephony.CarrierPrivileges.COLUMN_ALLOWED_SEGMENTS
        };
        Cursor cursor =
                mContentResolver.query(
                        uri,
                        projection,
                        Telephony.CarrierPrivileges.COLUMN_CARRIER_ID + "=?",
                        new String[] {"1"},
                        null);

        assertNotNull(cursor);
        assertEquals(2, cursor.getCount());

        // Verify Row 1
        assertTrue(cursor.moveToFirst());
        assertEquals(
                "com.test.app1",
                cursor.getString(
                        cursor.getColumnIndex(Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME)));
        assertTrue(
                java.util.Arrays.equals(
                        new byte[] {1, 1, 1},
                        cursor.getBlob(
                                cursor.getColumnIndex(
                                        Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH))));
        assertEquals(
                "[10,11]",
                cursor.getString(
                        cursor.getColumnIndex(
                                Telephony.CarrierPrivileges.COLUMN_ALLOWED_SEGMENTS)));

        // Verify Row 2
        assertTrue(cursor.moveToNext());
        assertEquals(
                "com.test.app2",
                cursor.getString(
                        cursor.getColumnIndex(Telephony.CarrierPrivileges.COLUMN_PACKAGE_NAME)));
        assertTrue(
                java.util.Arrays.equals(
                        new byte[] {2, 2, 2},
                        cursor.getBlob(
                                cursor.getColumnIndex(
                                        Telephony.CarrierPrivileges.COLUMN_CERTIFICATE_HASH))));
        assertEquals(
                "[12]",
                cursor.getString(
                        cursor.getColumnIndex(
                                Telephony.CarrierPrivileges.COLUMN_ALLOWED_SEGMENTS)));

        cursor.close();
    }
}
