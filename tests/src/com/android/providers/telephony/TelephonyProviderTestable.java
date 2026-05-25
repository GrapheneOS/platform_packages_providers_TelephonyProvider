/*
 * Copyright (C) 2015 The Android Open Source Project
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

import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.test.InstrumentationRegistry;

import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.telephony.flags.Flags;
import com.android.internal.telephony.util.WorkerThread;

import org.junit.Assert;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A subclass of TelephonyProvider used for testing on an in-memory database
 */
public class TelephonyProviderTestable extends TelephonyProvider {
    private static final String TAG = "TelephonyProviderTestable";

    @VisibleForTesting
    public static final String TEST_SPN = "testspn";

    private InMemoryTelephonyProviderDbHelper mDbHelper;
    private MockInjector mMockInjector;

    public TelephonyProviderTestable() {
        this(new MockInjector());
    }

    private TelephonyProviderTestable(MockInjector mockInjector) {
        super(mockInjector);
        mMockInjector = mockInjector;
    }

    @Override
    public boolean onCreate() {
        Log.d(TAG, "onCreate called: mDbHelper = new InMemoryTelephonyProviderDbHelper()");
        mDbHelper = new InMemoryTelephonyProviderDbHelper();
        s_apnSourceServiceExists = false;
        if (Flags.writeSimAsync()) {
            setBackupHandler(WorkerThread.getHandler());
        }
        return true;
    }

    // close mDbHelper database object
    protected void closeDatabase() {
        mDbHelper.close();
    }

    /**
     * Wait for any pending tasks on the backup handler to complete.
     */
    public void waitForBackup() {
        if (!Flags.writeSimAsync()) {
            return;
        }

        android.os.Handler handler = getBackupHandler();
        if (handler == null) {
            Log.d(TAG, "waitForBackup: handler is null, skipping");
            return;
        }

        Log.d(TAG, "waitForBackup: Waiting for background tasks to complete...");
        final CountDownLatch latch = new CountDownLatch(1);
        if (!handler.post(latch::countDown)) {
            Assert.fail("Failed to post countdown task to backup handler");
        }

        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                Assert.fail("Timeout waiting for backup tasks to complete");
            }
            Log.d(TAG, "waitForBackup: Background tasks completed");
        } catch (InterruptedException e) {
            Assert.fail("Interrupted while waiting for backup: " + e.getMessage());
        }
    }

    @Override
    synchronized Handler getBackupHandler() {
        Handler handler = super.getBackupHandler();
        if (Flags.writeSimAsync() && handler != null) {
            Looper looper = handler.getLooper();
            // If looper or its thread is null, it is likely a mock or an uninitialized handler.
            // In these cases, we skip healing to avoid NullPointerException and to protect
            // mocks from being overwritten.
            if (looper != null && looper.getThread() != null && !looper.getThread().isAlive()) {
                Log.d(TAG, "Backup thread is dead. Resetting WorkerThread for global recovery.");
                // Resetting the global WorkerThread ensures that its internal cache is cleared
                // and subsequent getHandler() calls return a live thread.
                WorkerThread.reset();
                handler = WorkerThread.getHandler();
                setBackupHandler(handler);
            }
        }
        return handler;
    }

    @Override
    SQLiteDatabase getReadableDatabase() {
        Log.d(TAG, "getReadableDatabase called");
        return mDbHelper.getReadableDatabase();
    }

    @Override
    SQLiteDatabase getWritableDatabase() {
        Log.d(TAG, "getWritableDatabase called");
        return mDbHelper.getWritableDatabase();
    }

    @Override
    void initDatabaseWithDatabaseHelper(SQLiteDatabase db) {
        Log.d(TAG, "initDatabaseWithDatabaseHelper called; doing nothing");
    }

    @Override
    boolean needApnDbUpdate() {
        Log.d(TAG, "needApnDbUpdate called; returning false");
        return false;
    }

    public void fakeCallingUid(int uid) {
        mMockInjector.fakeCallingUid(uid);
    }

    /**
     * An in memory DB for TelephonyProviderTestable to use
     */
    public static class InMemoryTelephonyProviderDbHelper extends SQLiteOpenHelper {


        public InMemoryTelephonyProviderDbHelper() {
            super(InstrumentationRegistry.getTargetContext(),
                    null,    // db file name is null for in-memory db
                    null,    // CursorFactory is null by default
                    1);      // db version is no-op for tests
            Log.d(TAG, "InMemoryTelephonyProviderDbHelper creating in-memory database");
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            // Set up the carriers table
            Log.d(TAG, "InMemoryTelephonyProviderDbHelper onCreate creating the carriers table");
            db.execSQL(getStringForCarrierTableCreation("carriers"));

            // set up the siminfo table
            Log.d(TAG, "InMemoryTelephonyProviderDbHelper onCreate creating the siminfo table");
            db.execSQL(getStringForSimInfoTableCreation("siminfo"));
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            Log.d(TAG, "InMemoryTelephonyProviderDbHelper onUpgrade doing nothing");
            return;
        }
    }

    static class MockInjector extends Injector {
        private int callingUid = 0;

        @Override
        int binderGetCallingUid() {
            return callingUid;
        }

        void fakeCallingUid(int uid) {
            callingUid = uid;
        }
    }
}
