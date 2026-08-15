/*
 * Copyright (C) 2017 The Android Open Source Project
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
 * limitations under the License
 */

package com.android.providers.telephony;

import static com.android.compatibility.common.util.SystemUtil.eventually;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

import android.content.ContentProvider;
import android.database.MatrixCursor;
import android.provider.Contacts;
import android.app.AppOpsManager;
import android.app.admin.DevicePolicyManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Process;
import android.os.UserHandle;
import android.platform.test.annotations.EnableFlags;
import android.provider.Telephony;
import android.telephony.SmsManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.telephony.emergency.EmergencyNumber;
import android.test.mock.MockContentResolver;
import android.util.Log;
import android.view.textclassifier.TextClassificationManager;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.filters.SmallTest;

import com.android.internal.telephony.ISms;
import com.android.internal.telephony.flags.Flags;
import com.android.internal.telephony.metrics.ReadRestrictionStatsLogger;

import junit.framework.TestCase;

import org.junit.Test;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Tests for testing CRUD operations of SmsProvider.
 * Uses a MockContentResolver to test insert
 * Uses SmsProviderTestable to set up in-memory database
 *
 * Build, install and run the tests by running the commands below:
 *     runtest --path <dir or file>
 *     runtest --path <dir or file> --test-method <testMethodName>
 *     e.g.)
 *         runtest --path tests/src/com/android/providers/telephony/SmsProviderTest.java \
 *                 --test-method testInsertUri
 */
public class SmsProviderTest extends TestCase {
    private static final String TAG = "SmsProviderTest";

    private Context mContext;
    private MockContentResolver mContentResolver;
    private SmsProviderTestable mSmsProviderTestable;
    @Mock private PackageManager mPackageManager;
    @Mock private Resources mMockResources;
    @Mock private SubscriptionManager mSubscriptionManager;
    @Mock private ReadRestrictionStatsLogger mReadRestrictionStatsLogger;

    private int notifyChangeCount;

    private final UserHandle mMyUserHandle = UserHandle.of(UserHandle.myUserId());

    private final String mFakePdu = "123abc";
    private final String mFakeAddress = "FakeAddress";
    private final String mFakeOriginatingAddr = "FakeDisplayAddress";
    private final String mFakeMessageBody = "FakeMessageBody";
    private final int mFakeRefNumber = 123;
    private final int mFakeSequence = 1;
    private final int mFakeCount = 1;
    private final int mFakePort = 1 << 19;
    private final long mDate = 0;

    private final Uri mRawUri =
            Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, "raw");
    private final Uri mRawUriPermanentDelete =
            Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, "raw/permanentDelete");

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockitoAnnotations.initMocks(this);
        mSmsProviderTestable = new SmsProviderTestable();
        mContext = spy(ApplicationProvider.getApplicationContext());
        TelephonyManager.setupISmsForTest(Mockito.mock(ISms.class));

        when(mContext.getSystemService(eq(Context.APP_OPS_SERVICE)))
                .thenReturn(mock(AppOpsManager.class));
        when(mContext.getSystemService(eq(Context.TELEPHONY_SERVICE)))
                .thenReturn(mock(TelephonyManager.class));
        when(mContext.getSystemService(eq(Context.DEVICE_POLICY_SERVICE)))
                .thenReturn(mock(DevicePolicyManager.class));

        when(mContext.checkCallingOrSelfPermission(anyString()))
                .thenReturn(PackageManager.PERMISSION_GRANTED);

        when(mMockResources
                        .getString(eq(com.android.internal.R.string.config_systemBluetoothStack)))
                .thenReturn("com.android.bluetooth");
        when(mContext.getResources()).thenReturn(mMockResources);
        when(mContext.getUserId()).thenReturn(0);

        when(mContext.getPackageManager()).thenReturn(mPackageManager);

        /**
         * This is used to give the SmsProviderTest a mocked context which takes a
         * SmsProvider and attaches it to the ContentResolver with telephony authority.
         * The mocked context also gives WRITE_APN_SETTINGS permissions
         */
        mContentResolver = new MockContentResolver() {
            @Override
            public void notifyChange(Uri uri, ContentObserver observer, boolean syncToNetwork,
                    int userHandle) {
                notifyChangeCount++;
            }
        };
        when(mContext.getContentResolver()).thenReturn(mContentResolver);

        // Add authority="sms" to given smsProvider
        ProviderInfo providerInfo = new ProviderInfo();
        providerInfo.authority = "sms";

        // Add context to given smsProvider
        mSmsProviderTestable.attachInfoForTesting(mContext, providerInfo);
        Log.d(TAG, "MockContextWithProvider: smsProvider.getContext(): "
                + mSmsProviderTestable.getContext());

        mSmsProviderTestable.mTextClassifier = mContext.getSystemService(
                        TextClassificationManager.class).getTextClassifier();
        ReadRestrictionStatsLogger.setInstance(mReadRestrictionStatsLogger);

        // Add given SmsProvider to mResolver with authority="sms" so that
        // mResolver can send queries to mSmsProvider
        mContentResolver.addProvider("sms", mSmsProviderTestable);
        Log.d(TAG, "MockContextWithProvider: Add SmsProvider to mResolver");
        notifyChangeCount = 0;

        int subid = SmsManager.getDefaultSmsSubscriptionId();

        when(mContext.getSystemService(SubscriptionManager.class)).thenReturn(mSubscriptionManager);
        List<SubscriptionInfo> subscriptionInfoList = new ArrayList<>();
        SubscriptionInfo subscriptionInfo1 = new SubscriptionInfo.Builder()
                .setId(subid)
                .setSimSlotIndex(0)
                .build();
        subscriptionInfoList.add(subscriptionInfo1);
        // Return subscriptions associated with SYSTEM user.
        doReturn(subscriptionInfoList).when(mSubscriptionManager)
                .getSubscriptionInfoListAssociatedWithUser(mMyUserHandle);
        doReturn(true).when(mSubscriptionManager).isSubscriptionAssociatedWithUser(subid,
                mMyUserHandle);
    }

    @Override
    protected void tearDown() throws Exception {
        super.tearDown();
        mSmsProviderTestable.closeDatabase();
    }

    @Test
    @SmallTest
    public void testInsertUri() {
        // insert test contentValues
        final ContentValues values = new ContentValues();
        values.put(Telephony.Sms.ADDRESS, "12345");
        values.put(Telephony.Sms.BODY, "test");
        values.put(Telephony.Sms.DATE, System.currentTimeMillis()); // milliseconds
        values.put(Telephony.Sms.SEEN, 1);
        values.put(Telephony.Sms.READ, 1);
        values.put(Telephony.Sms.THREAD_ID, 1);

        // test for sms table
        Log.d(TAG, "testInsertSmsTable Inserting contentValues: " + values);
        assertEquals(Uri.parse("content://sms/1"),
                mContentResolver.insert(Uri.parse("content://sms"), values));
        assertEquals(Uri.parse("content://sms/2"),
                mContentResolver.insert(Uri.parse("content://sms"), values));

        // test for attachments table
        values.clear();
        values.put("sms_id", 1);
        values.put("content_url", "test");
        values.put("offset", 0);
        Log.d(TAG, "testInsertAttachmentTable Inserting contentValues: " + values);
        assertEquals(Uri.parse("content://sms/attachments/1"),
                mContentResolver.insert(Uri.parse("content://sms/attachments"), values));
    }

    @Test
    @SmallTest
    @EnableFlags(Flags.FLAG_SECURE_ACCESS_TO_RESTRICTED_RCS_MESSAGES)
    public void testInsert_logsReadRestrictionStats() {
        // insert test contentValues
        final ContentValues values = new ContentValues();
        values.put(Telephony.Sms.ADDRESS, "12345");
        values.put(Telephony.Sms.BODY, "test");
        values.put(Telephony.ReadRestriction.RESTRICTED, true);
        values.put(Telephony.Sms.THREAD_ID, 1);

        mContentResolver.insert(Uri.parse("content://sms"), values);

        verify(mReadRestrictionStatsLogger)
                .onMessageInserted(
                ReadRestrictionStatsLogger.ContentProvider.SMS, Process.myUid(), true);
    }

    @Test
    @SmallTest
    @EnableFlags(Flags.FLAG_SECURE_ACCESS_TO_RESTRICTED_RCS_MESSAGES)
    public void testUpdate_downgradeToUnrestricted_logsReadRestrictionStats() {
        // insert test contentValues
        final ContentValues values = new ContentValues();
        values.put(Telephony.Sms.ADDRESS, "12345");
        values.put(Telephony.Sms.BODY, "test");
        values.put(Telephony.ReadRestriction.RESTRICTED, true);
        values.put(Telephony.Sms.THREAD_ID, 1);

        Uri messageUri = mContentResolver.insert(Uri.parse("content://sms"), values);

        final ContentValues updateValues = new ContentValues();
        updateValues.put(Telephony.ReadRestriction.RESTRICTED, false);
        mContentResolver.update(messageUri, updateValues, null, null);

        verify(mReadRestrictionStatsLogger)
                .onMessageUnrestricted(
                ReadRestrictionStatsLogger.ContentProvider.SMS, Process.myUid());
    }

    @Test
    @SmallTest
    public void testRawTableInsert() {
        // insert test contentValues
        assertEquals(Uri.parse("content://sms/raw/1"),
                mContentResolver.insert(mRawUri, getFakeRawValue()));

        // Query and confirm contents.
        Cursor cursor = mContentResolver.query(mRawUri, null, null, null, null);
        assertEquals(1, cursor.getCount());
        cursor.moveToNext();
        assertEquals(mFakePdu, cursor.getString(cursor.getColumnIndex("pdu")));
        assertEquals(mFakeAddress, cursor.getString(cursor.getColumnIndex("address")));
        assertEquals(mFakeOriginatingAddr,
                cursor.getString(cursor.getColumnIndex("display_originating_addr")));
        assertEquals(mFakeMessageBody, cursor.getString(cursor.getColumnIndex("message_body")));
        assertEquals(mDate, cursor.getInt(cursor.getColumnIndex("date")));
        assertEquals(mFakePort, cursor.getInt(cursor.getColumnIndex("destination_port")));
        assertEquals(mFakeRefNumber, cursor.getInt(cursor.getColumnIndex("reference_number")));
        assertEquals(mFakeSequence, cursor.getInt(cursor.getColumnIndex("sequence")));
        assertEquals(mFakeCount, cursor.getInt(cursor.getColumnIndex("count")));
        assertEquals(0, cursor.getInt(cursor.getColumnIndex("deleted")));

        // Insert another two.
        assertEquals(Uri.parse("content://sms/raw/2"),
                mContentResolver.insert(mRawUri, getFakeRawValue()));
        assertEquals(Uri.parse("content://sms/raw/3"),
                mContentResolver.insert(mRawUri, getFakeRawValue()));

        cursor.close();
    }

    @Test
    @SmallTest
    public void testRawTableDelete() throws Exception {
        assertEquals(Uri.parse("content://sms/raw/1"),
                mContentResolver.insert(mRawUri, getFakeRawValue()));

        // Mark as deleted.
        String where = "reference_number=?";
        String[] whereArgs = {Integer.toString(mFakeRefNumber)};
        assertEquals(1, mContentResolver.delete(mRawUri, where, whereArgs));

        // The row should still be in table, with column "deleted" to be 1.
        Cursor cursor = mSmsProviderTestable.mDeOpenHelper.getReadableDatabase().query(
                "raw", null, null, null, null, null, null);
        assertEquals(1, cursor.getCount());
        cursor.moveToNext();
        assertEquals(1, cursor.getInt(cursor.getColumnIndex("deleted")));
        cursor.close();

        // The deleted row should be purged.
        cursor = mContentResolver.query(mRawUri, null, null, null, null);
        assertEquals(0, cursor.getCount());

        // Permanent delete all rows.
        assertEquals(Uri.parse("content://sms/raw/1"),
                mContentResolver.insert(mRawUri, getFakeRawValue()));
        assertEquals(Uri.parse("content://sms/raw/2"),
                mContentResolver.insert(mRawUri, getFakeRawValue()));
        assertEquals(2, mContentResolver.delete(mRawUriPermanentDelete, null, null));
        cursor = mSmsProviderTestable.mDeOpenHelper.getReadableDatabase().query(
                "raw", null, null, null, null, null, null);
        assertEquals(0, cursor.getCount());
        cursor.close();
    }

    @Test
    @SmallTest
    public void testRawTableDelete_unauthorizedSubscription() throws Exception {
        int subId = 1;
        // Associate subId 1 with user.
        List<SubscriptionInfo> subList = new ArrayList<>();
        subList.add(new SubscriptionInfo.Builder().setId(subId).build());
        doReturn(subList).when(mSubscriptionManager)
                .getSubscriptionInfoListAssociatedWithUser(mMyUserHandle);
        doReturn(true).when(mSubscriptionManager)
                .isSubscriptionAssociatedWithUser(subId, mMyUserHandle);

        // Insert raw message.
        ContentValues values = getFakeRawValue();
        values.put(Telephony.Sms.SUBSCRIPTION_ID, subId);
        Uri insertedUri = mContentResolver.insert(mRawUri, values);
        assertNotNull(insertedUri);

        // Mock SubscriptionManager to return empty list of subscriptions for the user,
        // making the user unauthorized for the subId 1.
        doReturn(new ArrayList<>()).when(mSubscriptionManager)
                .getSubscriptionInfoListAssociatedWithUser(mMyUserHandle);
        doReturn(false).when(mSubscriptionManager)
                .isSubscriptionAssociatedWithUser(subId, mMyUserHandle);

        // Attempt to delete. It should return 0 rows deleted.
        String where = "reference_number=?";
        String[] whereArgs = {Integer.toString(mFakeRefNumber)};
        assertEquals(0, mContentResolver.delete(mRawUri, where, whereArgs));

        // Verify the row is still in the database.
        Cursor cursor = mSmsProviderTestable.mDeOpenHelper.getReadableDatabase().query(
                "raw", null, null, null, null, null, null);
        assertEquals(1, cursor.getCount());
        cursor.close();

        // Attempt to delete via permanent delete. It should also return 0.
        assertEquals(0, mContentResolver.delete(mRawUriPermanentDelete, where, whereArgs));

        // Verify it is still there.
        cursor = mSmsProviderTestable.mDeOpenHelper.getReadableDatabase().query(
                "raw", null, null, null, null, null, null);
        assertEquals(1, cursor.getCount());
        cursor.close();
    }

    @Test
    @SmallTest
    public void testRawTableInsert_nonSystemPhone_fails() {
        mSmsProviderTestable.mIsCallerSystemOrPhone = false;
        assertNull(mContentResolver.insert(mRawUri, getFakeRawValue()));
    }

    @Test
    @SmallTest
    public void testRawTableDelete_nonSystemPhone_fails() {
        // First insert with system permission
        mSmsProviderTestable.mIsCallerSystemOrPhone = true;
        assertEquals(Uri.parse("content://sms/raw/1"),
                mContentResolver.insert(mRawUri, getFakeRawValue()));

        // Then attempt delete without system permission
        mSmsProviderTestable.mIsCallerSystemOrPhone = false;
        String where = "reference_number=?";
        String[] whereArgs = {Integer.toString(mFakeRefNumber)};
        assertEquals(0, mContentResolver.delete(mRawUri, where, whereArgs));
    }

    @Test
    @SmallTest
    public void testRawTablePermanentDelete_nonSystemPhone_fails() {
        // First insert with system permission
        mSmsProviderTestable.mIsCallerSystemOrPhone = true;
        assertEquals(Uri.parse("content://sms/raw/1"),
                mContentResolver.insert(mRawUri, getFakeRawValue()));

        // Then attempt permanent delete without system permission
        mSmsProviderTestable.mIsCallerSystemOrPhone = false;
        assertEquals(0, mContentResolver.delete(mRawUriPermanentDelete, null, null));
    }

    @Test
    @SmallTest
    public void testQuery_withUnbalancedParentheses_returnsNull() {
        Uri testUri = Telephony.Sms.CONTENT_URI;
        String[] projection = new String[]{Telephony.Sms._ID};
        // Verify to check for unbalanced parentheses
        String maliciousSelection = "1=1) OR (1=1";

        Cursor cursor = mSmsProviderTestable.query(testUri, projection, maliciousSelection, null,
                null);
        assertNull("Cursor should be null due to caught exception for unbalanced parentheses",
                cursor);
    }

    @Test
    @SmallTest
    public void testDelete_withUnbalancedParentheses_returnsZero() {
        Uri testUri = Telephony.Sms.CONTENT_URI;
        String maliciousSelection = "1=1) OR (1=1";
        int count = mSmsProviderTestable.delete(testUri, maliciousSelection, null);
        assertEquals(0, count);
    }

    @Test
    @SmallTest
    public void testUpdate_withUnbalancedParentheses_returnsZero() {
        Uri testUri = Telephony.Sms.CONTENT_URI;
        ContentValues values = new ContentValues();
        values.put(Telephony.Sms.READ, 1);
        String maliciousSelection = "1=1) OR (1=1";
        int count = mSmsProviderTestable.update(testUri, values, maliciousSelection, null);
        assertEquals(0, count);
    }


    @Test
    @SmallTest
    @EnableFlags(Flags.FLAG_SECURE_ACCESS_TO_RESTRICTED_RCS_MESSAGES)
    public void testQuery_triesToReadAllMessages_logsReadRestrictionStats() {
                final ContentValues values = new ContentValues();
        values.put(Telephony.Sms.ADDRESS, "12345");
        values.put(Telephony.Sms.BODY, "test");
        values.put(Telephony.ReadRestriction.RESTRICTED, true);
        values.put(Telephony.Sms.THREAD_ID, 1);

        Uri uri = mContentResolver.insert(Uri.parse("content://sms"), values);

        SQLiteDatabase db = mSmsProviderTestable.mCeOpenHelper.getWritableDatabase();
        try {
            db.execSQL(
                    "CREATE VIEW IF NOT EXISTS sms_restricted AS SELECT _id, thread_id, address, "
                            + "person, date, date_sent, protocol, read, status, type, "
                            + "reply_path_present, subject, body, service_center, locked, sub_id,"
                            + " error_code, creator, seen, read_restriction"
                            + " FROM sms WHERE (type=1 OR type=2)");

            // Query directly from the database to avoid restricted view issues in tests
            try (Cursor cursor = mSmsProviderTestable.query(Telephony.Sms.CONTENT_URI, null, null,
                    null, null)) {
                assertTrue(cursor.moveToFirst());
            }
            verify(mReadRestrictionStatsLogger)
                    .onRestrictedMessagesQueried(
                    ReadRestrictionStatsLogger.ContentProvider.SMS, Process.myUid(), true);
        } finally {
            try {
                db.execSQL("DROP VIEW IF EXISTS sms_restricted");
            } catch (Exception e) {
                Log.e(TAG, "Failed to drop sms_restricted view after test.", e);
            }
        }
    }

    @Test
    @SmallTest
    public void testQuery_withMaliciousClosingParenthesis_returnsNull() {
        Uri testUri = Telephony.Sms.CONTENT_URI;
        String[] projection = new String[]{Telephony.Sms._ID};
        // Verify to check for a closing parenthesis at the beginning
        String maliciousSelection = ") OR (1=1";

        Cursor cursor = mSmsProviderTestable.query(testUri, projection, maliciousSelection, null,
                null);
        assertNull(
                "Cursor should be null due to caught exception for malicious closing parenthesis",
                cursor);
    }

    @Test
    @SmallTest
    public void testQuery_withProperlyBalancedParentheses_doesNotReturnNull() {
        Uri testUri = Telephony.Sms.CONTENT_URI;
        String[] projection = new String[]{Telephony.Sms._ID};
        String[] normalSelections = {
                "(" + Telephony.Sms.READ + "=1)",  // Original test
                "",                                // New: Empty selection
                Telephony.Sms.READ + "=1"          // New: Selection without parentheses
        };

        SQLiteDatabase db = mSmsProviderTestable.mCeOpenHelper.getWritableDatabase();
        try {
            db.execSQL(
                    "CREATE VIEW IF NOT EXISTS sms_restricted AS SELECT _id, thread_id, address, "
                            + "person, date, date_sent, protocol, read, status, type, "
                            + "reply_path_present, subject, body, service_center, locked, sub_id,"
                            + " error_code, creator, seen, read_restriction"
                            + " FROM sms WHERE (type=1 OR type=2)");

            for (String selection : normalSelections) {
                Cursor cursor = null;
                try {
                    cursor = mSmsProviderTestable.query(testUri, projection, selection, null, null);
                    assertNotNull("Cursor should not be null for selection: \"" + selection + "\"",
                            cursor);
                } catch (IllegalArgumentException e) {
                    if (e.getMessage() != null && e.getMessage().contains("Unbalanced brackets")) {
                        fail("Should not have thrown IllegalArgumentException for selection '"
                                + selection + "': " + e.getMessage());
                    }
                    Log.e(TAG,
                            "Unexpected IllegalArgumentException for selection '" + selection + "'",
                            e);
                    fail("Unexpected IllegalArgumentException for selection '" + selection + "': "
                            + e.getMessage());
                } finally {
                    if (cursor != null) {
                        cursor.close();
                    }
                }
            }
        } finally {
            try {
                db.execSQL("DROP VIEW IF EXISTS sms_restricted");
            } catch (Exception e) {
                Log.e(TAG, "Failed to drop sms_restricted view after test.", e);
            }
        }
    }

    @Test
    @SmallTest
    public void testQuery_withMaliciousProjection_rejected() {
        Uri testUri = Telephony.Sms.CONTENT_URI;
        // Malicious projection attempting to execute a subquery or inject SQL
        String[] maliciousProjection = new String[]{"_id", "(SELECT * FROM sms)"};

        try {
            Cursor cursor = mSmsProviderTestable.query(testUri, maliciousProjection, null, null,
                    null);
            assertNull("Cursor should be null due to caught exception for malicious projection",
                    cursor);
        } catch (IllegalArgumentException e) {
            // Expected behavior if strict query validation throws
        }
    }

    @Test
    @SmallTest
    public void testQuery_withMaliciousSortOrder_rejected() {
        Uri testUri = Telephony.Sms.CONTENT_URI;
        String[] projection = new String[]{Telephony.Sms._ID};
        // Malicious sortOrder attempting to inject SQL
        String maliciousSortOrder = "date DESC; DROP TABLE sms;";

        try {
            Cursor cursor = mSmsProviderTestable.query(testUri, projection, null, null,
                    maliciousSortOrder);
            assertNull("Cursor should be null due to caught exception for malicious sortOrder",
                    cursor);
        } catch (IllegalArgumentException e) {
            // Expected behavior if strict query validation throws
        }
    }

    @Test
    @SmallTest
    public void testOtpUpdate_whenDbLocked_retries() {
        try {
            mSmsProviderTestable.mLockedExceptionCountToSimulate = 1;
            mSmsProviderTestable.mUpdateCallCount = 0;
            mSmsProviderTestable.scheduleOtpCheck(Uri.parse("content://sms/1"),
                    "Your OTP code is 123456");
            eventually(() ->
                    assertEquals(2, mSmsProviderTestable.mUpdateCallCount)
            );
        } finally {
            mSmsProviderTestable.mLockedExceptionCountToSimulate = 0;
        }
    }

    @Test
    @SmallTest
    public void testOtpUpdate_whenRetryLimitExceeded_stopsGracefully() {
        try {
            mSmsProviderTestable.mLockedExceptionCountToSimulate =
                    SmsProvider.MAX_DB_UPDATE_ATTEMPTS + 1;
            mSmsProviderTestable.mUpdateCallCount = 0;
            mSmsProviderTestable.scheduleOtpCheck(Uri.parse("content://sms/1"),
                    "Your OTP code is 123456");
            eventually(() ->
                    assertEquals(SmsProvider.MAX_DB_UPDATE_ATTEMPTS,
                            mSmsProviderTestable.mUpdateCallCount)
            );
        } finally {
            mSmsProviderTestable.mLockedExceptionCountToSimulate = 0;
        }
    }

    @Test
    @SmallTest
    public void testInsertOldOtp_skipsClassification() {
        final ContentValues values = new ContentValues();
        values.put(Telephony.Sms.ADDRESS, "12345");
        values.put(Telephony.Sms.BODY, "Your OTP code is 123456");
        // 4 hours ago
        long oldDate = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(4);
        values.put(Telephony.Sms.DATE, oldDate);
        values.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX);
        values.put(Telephony.Sms.THREAD_ID, 1);

        Uri uri = mContentResolver.insert(Uri.parse("content://sms"), values);
        assertNotNull(uri);

        // Query directly from the database to avoid restricted view issues in tests
        try (Cursor cursor = mSmsProviderTestable.mCeOpenHelper.getReadableDatabase().query(
                "sms", new String[]{Telephony.Sms.CONTAINS_OTP},
                "_id=?", new String[]{uri.getLastPathSegment()}, null, null, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(Telephony.Sms.OTP_TYPE_NONE, cursor.getInt(0));
        }
    }

    @Test
    @SmallTest
    public void testInsertRecentOtp_triggersClassification() {
        mSmsProviderTestable.mScheduleOtpCheckLatch = new CountDownLatch(1);
        try {
            final ContentValues values = new ContentValues();
            values.put(Telephony.Sms.ADDRESS, "12345");
            values.put(Telephony.Sms.BODY, "Your OTP code is 123456");
            // 1 hour ago
            long recentDate = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1);
            values.put(Telephony.Sms.DATE, recentDate);
            values.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX);
            values.put(Telephony.Sms.THREAD_ID, 1);

            Uri uri = mContentResolver.insert(Uri.parse("content://sms"), values);
            assertNotNull(uri);

            // Query directly from the database to avoid restricted view issues in tests
            try (Cursor cursor = mSmsProviderTestable.mCeOpenHelper.getReadableDatabase().query(
                    "sms", new String[]{Telephony.Sms.CONTAINS_OTP},
                    "_id=?", new String[]{uri.getLastPathSegment()}, null, null, null)) {
                assertTrue(cursor.moveToFirst());
                // Should be PENDING initially
                assertEquals(Telephony.Sms.OTP_TYPE_PENDING, cursor.getInt(0));
            }

            // Unblock background scheduleOtpCheck task
            mSmsProviderTestable.mScheduleOtpCheckLatch.countDown();

            // Wait for classification to finish to avoid IllegalStateException in tearDown
            eventually(() -> {
                try (Cursor c = mSmsProviderTestable.mCeOpenHelper.getReadableDatabase().query(
                        "sms", new String[]{Telephony.Sms.CONTAINS_OTP},
                        "_id=?", new String[]{uri.getLastPathSegment()}, null, null, null)) {
                    assertTrue(c.moveToFirst());
                    int containsOtp = c.getInt(0);
                    assertTrue("OTP classification should no longer be PENDING. Current value: "
                                    + containsOtp,
                            containsOtp != Telephony.Sms.OTP_TYPE_PENDING);
                }
            });
        } finally {
            if (mSmsProviderTestable.mScheduleOtpCheckLatch != null) {
                mSmsProviderTestable.mScheduleOtpCheckLatch.countDown();
                mSmsProviderTestable.mScheduleOtpCheckLatch = null;
            }
        }
    }

    @Test
    @SmallTest
    public void testQuery_restrictedUser_cannotReadEmergencySmsOfOtherUser() {
        // 1. Mock TelephonyManager to return "911" as emergency number,
        // and isEmergencyNumber("911") as true.
        // Also mock FEATURE_TELEPHONY_CALLING to return true.
        when(mPackageManager.hasSystemFeature(
                PackageManager.FEATURE_TELEPHONY_CALLING)).thenReturn(true);
        TelephonyManager mockTelephonyManager = mock(TelephonyManager.class);
        when(mContext.getSystemService(TelephonyManager.class)).thenReturn(mockTelephonyManager);
        when(mContext.getSystemService(Context.TELEPHONY_SERVICE)).thenReturn(mockTelephonyManager);

        List<EmergencyNumber> emergencyNumberList = new ArrayList<>();
        emergencyNumberList.add(new EmergencyNumber("911", "us", "000",
                EmergencyNumber.EMERGENCY_SERVICE_CATEGORY_POLICE, null, 0, 0));
        Map<Integer, List<EmergencyNumber>> emergencyNumberMap = Map.of(-1, emergencyNumberList);
        when(mockTelephonyManager.getEmergencyNumberList()).thenReturn(emergencyNumberMap);
        when(mockTelephonyManager.isEmergencyNumber("911")).thenReturn(true);

        // 2. Insert an emergency SMS (address = 911) with subId = 1 (simulating victim's SMS)
        final ContentValues values = new ContentValues();
        values.put(Telephony.Sms.ADDRESS, "911");
        values.put(Telephony.Sms.BODY, "emergency text");
        values.put(Telephony.Sms.SUBSCRIPTION_ID, 1);
        values.put(Telephony.Sms.THREAD_ID, 1);
        Uri insertedUri = mContentResolver.insert(Uri.parse("content://sms"), values);
        assertNotNull(insertedUri);

        // 3. Mock SubscriptionManager to return ONLY subId = 2 for the caller (simulating caller
        // has no access to subId 1)
        List<SubscriptionInfo> subscriptionInfoList = new ArrayList<>();
        SubscriptionInfo subscriptionInfo2 = new SubscriptionInfo.Builder()
                .setId(2)
                .setSimSlotIndex(1)
                .build();
        subscriptionInfoList.add(subscriptionInfo2);
        when(mSubscriptionManager.getSubscriptionInfoListAssociatedWithUser(mMyUserHandle))
                .thenReturn(subscriptionInfoList);
        when(mSubscriptionManager.isSubscriptionAssociatedWithUser(2, mMyUserHandle))
                .thenReturn(true);
        when(mSubscriptionManager.isSubscriptionAssociatedWithUser(1, mMyUserHandle))
                .thenReturn(false);

        // 4. Ensure we have the sms_restricted view created
        SQLiteDatabase db = mSmsProviderTestable.mCeOpenHelper.getWritableDatabase();
        db.execSQL(
                "CREATE VIEW IF NOT EXISTS sms_restricted AS SELECT _id, thread_id, address, "
                        + "person, date, date_sent, protocol, read, status, type, "
                        + "reply_path_present, subject, body, service_center, locked, sub_id,"
                        + " error_code, creator, seen, read_restriction"
                        + " FROM sms WHERE (type=1 OR type=2)");

        try {
            // 5. Query SMS as a restricted caller
            Cursor cursor = mSmsProviderTestable.query(
                    Telephony.Sms.CONTENT_URI, null, null, null, null);

            // 6. Verify result
            // BUGGY: The query will return the message because "address = 911" matches the
            // emergency OR clause.
            // FIXED: The query should return 0 rows because the caller only has access to subId 2.
            assertNotNull(cursor);
            assertEquals(
                    "Restricted caller should not be able to read emergency SMS of other"
                            + " subscriptions",
                    0, cursor.getCount());
            cursor.close();
        } finally {
            db.execSQL("DROP VIEW IF EXISTS sms_restricted");
        }
    }

    private ContentValues getFakeRawValue() {
        ContentValues values = new ContentValues();
        values.put("pdu", mFakePdu);
        values.put("date", mDate);
        values.put("destination_port", mFakePort);
        values.put("address", mFakeAddress);
        values.put("display_originating_addr", mFakeOriginatingAddr);
        values.put("reference_number", mFakeRefNumber);
        values.put("sequence", mFakeSequence);
        values.put("count", mFakeCount);
        values.put("message_body", mFakeMessageBody);

        return values;
    }

    @Test
    @SmallTest
    public void testInsertInboxSmsQueriesContactsAndPopulatesPerson() {
        final String address = "+14255550251";
        final long expectedPersonId = 123L;

        ContentProvider fakeContactsProvider = new ContentProvider() {
            @Override
            public boolean onCreate() { return true; }

            @Override
            public Cursor query(Uri uri, String[] projection, String selection,
                    String[] selectionArgs, String sortOrder) {
                String filterUri = Contacts.Phones.CONTENT_FILTER_URL
                        .toString();
                if (uri.toString().startsWith(filterUri)) {
                    String queryAddress = uri.getLastPathSegment();
                    if (address.equals(queryAddress)) {
                        String[] cols = projection != null ? projection
                                : new String[] {Contacts.Phones.PERSON_ID};
                        MatrixCursor cursor = new MatrixCursor(cols);
                        cursor.addRow(new Object[] {expectedPersonId});
                        return cursor;
                    }
                }
                return null;
            }
            @Override
            public String getType(Uri uri) { return null; }
            @Override
            public Uri insert(Uri uri, ContentValues values) { return null; }
            @Override
            public int delete(Uri uri, String selection, String[] selectionArgs) {
                return 0;
            }
            @Override
            public int update(Uri uri, ContentValues values, String selection,
                    String[] selectionArgs) {
                return 0;
            }
        };

        // Initialize the fake provider with a context to avoid NPE in validateIncomingUri
        ProviderInfo info = new ProviderInfo();
        info.authority = Contacts.AUTHORITY;
        fakeContactsProvider.attachInfo(mContext, info);

        mContentResolver.addProvider(Contacts.AUTHORITY, fakeContactsProvider);

        final ContentValues values = new ContentValues();
        values.put(Telephony.Sms.ADDRESS, address);
        values.put(Telephony.Sms.BODY, "test inbox");
        values.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX);
        values.put(Telephony.Sms.THREAD_ID, 1L); // Bypass thread ID allocation

        Uri uri = mContentResolver.insert(Telephony.Sms.CONTENT_URI, values);
        assertNotNull(uri);

        // Query the database to verify the person column is populated
        Cursor cursor = mContentResolver.query(
                uri,
                new String[] {Telephony.Sms.PERSON},
                /* selection= */ null,
                /* selectionArgs= */ null,
                /* sortOrder= */ null);
        assertNotNull(cursor);
        try {
            assertTrue(cursor.moveToFirst());
            assertEquals(expectedPersonId, cursor.getLong(0));
        } finally {
            cursor.close();
        }
    }

    @Test
    @SmallTest
    public void testDeleteSmsAllIdWithDifferentSubIdFails() {
        int mySubId = SmsManager.getDefaultSmsSubscriptionId();
        int otherSubId = mySubId + 1;
        if (otherSubId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            otherSubId++;
        }

        // Associate otherSubId with the user temporarily to allow insertion
        doReturn(true).when(mSubscriptionManager)
                .isSubscriptionAssociatedWithUser(otherSubId, mMyUserHandle);

        // Insert a message belonging to otherSubId
        final ContentValues values = new ContentValues();
        values.put(Telephony.Sms.SUBSCRIPTION_ID, otherSubId);
        values.put(Telephony.Sms.ADDRESS, "123456");
        values.put(Telephony.Sms.BODY, "Test message");
        values.put(Telephony.Sms.THREAD_ID, 1L); // Bypass thread ID allocation

        Uri uri = mContentResolver.insert(Telephony.Sms.CONTENT_URI, values);
        assertNotNull(uri);
        long messageId = Long.parseLong(uri.getLastPathSegment());

        // Disassociate otherSubId from the user to simulate different user context
        doReturn(false).when(mSubscriptionManager)
                .isSubscriptionAssociatedWithUser(otherSubId, mMyUserHandle);
        // Ensure mySubId is still associated
        doReturn(true).when(mSubscriptionManager)
                .isSubscriptionAssociatedWithUser(mySubId, mMyUserHandle);

        // Configure getSubscriptionInfoListAssociatedWithUser to only return mySubId
        List<SubscriptionInfo> subscriptionInfoList = new ArrayList<>();
        SubscriptionInfo subscriptionInfo1 = new SubscriptionInfo.Builder()
                .setId(mySubId)
                .setSimSlotIndex(0)
                .build();
        subscriptionInfoList.add(subscriptionInfo1);
        doReturn(subscriptionInfoList).when(mSubscriptionManager)
                .getSubscriptionInfoListAssociatedWithUser(mMyUserHandle);

        // Attempt to delete the message by ID
        Uri deleteUri = Uri.withAppendedPath(
                Telephony.Sms.CONTENT_URI, String.valueOf(messageId));
        int deletedRows = mContentResolver.delete(deleteUri, null, null);

        // Assertions: With the fix, deletedRows should be 0.
        // Without the fix, it would be 1.
        assertEquals(0, deletedRows);

        // Verify the message is still in the database by re-associating otherSubId
        doReturn(true).when(mSubscriptionManager)
                .isSubscriptionAssociatedWithUser(otherSubId, mMyUserHandle);
        subscriptionInfoList.add(new SubscriptionInfo.Builder()
                .setId(otherSubId)
                .setSimSlotIndex(1)
                .build());
        doReturn(subscriptionInfoList).when(mSubscriptionManager)
                .getSubscriptionInfoListAssociatedWithUser(mMyUserHandle);

        Cursor checkCursor = mContentResolver.query(deleteUri, null, null, null, null);
        assertNotNull(checkCursor);
        assertEquals(1, checkCursor.getCount());
        checkCursor.close();
    }
}
