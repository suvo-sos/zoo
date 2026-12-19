package com.zoo

import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.zoo.openclaw.HandsFreeChat

/**
 * Transparent trampoline that asks for the RECORD_AUDIO permission
 * (hands-free chat). Needed because the island can be hosted by the
 * overlay accessibility service, which has no activity to ask from.
 * Reports the outcome to HandsFreeChat and finishes immediately.
 */
class MicPermissionActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        android.util.Log.i("HandsFree", "MicPermissionActivity created")
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            HandsFreeChat.onMicPermissionResult(true)
            finish()
            return
        }
        requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQUEST_CODE)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE) {
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            HandsFreeChat.onMicPermissionResult(granted)
        }
        finish()
    }

    private companion object {
        const val REQUEST_CODE = 4211
    }
}
