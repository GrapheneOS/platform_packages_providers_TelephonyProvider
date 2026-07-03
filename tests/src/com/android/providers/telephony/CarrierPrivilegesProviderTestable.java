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

import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import com.android.providers.telephony.CarrierPrivilegesProto;

/** A subclass of CarrierPrivilegesProvider used for testing on an in-memory database */
public class CarrierPrivilegesProviderTestable extends CarrierPrivilegesProvider {
    private static final String TAG = CarrierPrivilegesProviderTestable.class.getSimpleName();

    private InMemoryDbHelper mDbHelper;
    private CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig mMockConfig;

    public void setMockConfig(CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig config) {
        mMockConfig = config;
    }

    @Override
    protected CarrierPrivilegesProto.SegmentedCarrierPrivilegesConfig getUpdateConfig() {
        if (mMockConfig != null) {
            return mMockConfig;
        }
        // MockContext does not support getAssets(), so calling super will throw.
        // Return null to indicate no update config available.
        return null;
    }

    @Override
    public boolean onCreate() {
        Log.d(TAG, "onCreate called");
        mDbHelper = new InMemoryDbHelper();
        return true;
    }

    protected void closeDatabase() {
        mDbHelper.close();
    }

    @Override
    SQLiteDatabase getReadableDatabase() {
        return mDbHelper.getReadableDatabase();
    }

    @Override
    SQLiteDatabase getWritableDatabase() {
        return mDbHelper.getWritableDatabase();
    }

    void initializeForTesting(Context context) {
        ProviderInfo providerInfo = new ProviderInfo();
        providerInfo.authority = CarrierPrivilegesProvider.AUTHORITY;
        attachInfoForTesting(context, providerInfo);
    }

    public static class InMemoryDbHelper extends SQLiteOpenHelper {
        public InMemoryDbHelper() {
            super(null, null, null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL(
                    CarrierPrivilegesProvider.getStringForTableCreation(
                            CarrierPrivilegesProvider.CARRIER_PRIVILEGES_TABLE));
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            // Do nothing
        }
    }
}
