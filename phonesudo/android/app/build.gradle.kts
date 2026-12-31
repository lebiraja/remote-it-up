// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
plugins { id("com.android.application") }

android {
    namespace = "dev.remoteitup.phonesudo"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.remoteitup.phonesudo"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes {
        // Always install the release build: a debuggable app can be tampered with over adb.
        release { signingConfig = signingConfigs.getByName("debug") }
    }
}
