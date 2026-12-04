package dev.andikune.iottools.tools.common

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

object StorageAccess {
    private const val WRITE_PERMISSION_REQUEST = 4701

    fun hasDirectFileAccess(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
        Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> true
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        else -> true
    }

    fun requestDirectFileAccess(context: Context) {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(intent) }.onFailure {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                Toast.makeText(
                    context,
                    "Aktifkan izin Kelola semua file untuk menyimpan APK ke folder IO Tools.",
                    Toast.LENGTH_LONG
                ).show()
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                if (context is Activity) {
                    ActivityCompat.requestPermissions(
                        context,
                        arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                        WRITE_PERMISSION_REQUEST
                    )
                } else {
                    Toast.makeText(context, "Berikan izin penyimpanan melalui pengaturan aplikasi.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun updateDirectory(): java.io.File =
        java.io.File(Environment.getExternalStorageDirectory(), "IO Tools/Pembaruan Aplikasi")
}
