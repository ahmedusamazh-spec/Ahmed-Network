package com.myrtr.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject
import java.net.InetAddress

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val LOCATION_REQ = 101
    private var isUnlocked = false

    private val securePrefs by lazy {
        val masterKey = MasterKey.Builder(this)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            this,
            "my_rtr_secure_vault",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.addJavascriptInterface(AndroidBridge(this), "AndroidBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                pushRealWifiInfo()
                if (isUnlocked) {
                    pushSecureCredentials()
                }
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
                LOCATION_REQ
            )
        }

        promptBiometricUnlock()
    }

    private fun promptBiometricUnlock() {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

        val canAuth = BiometricManager.from(this).canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            // Device has no biometric/PIN lock set; load app with built-in PIN lock
            isUnlocked = true
            webView.loadUrl("file:///android_asset/my-rtr.html")
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val biometricPrompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    isUnlocked = true
                    webView.loadUrl("file:///android_asset/my-rtr.html")
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    Toast.makeText(this@MainActivity, errString, Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("My RTR — فتح الخزنة الآمنة")
            .setSubtitle("استخدم البصمة أو قفل الجهاز للوصول لبيانات الراوتر")
            .setAllowedAuthenticators(authenticators)
            .build()

        biometricPrompt.authenticate(promptInfo)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_REQ) {
            pushRealWifiInfo()
        }
    }

    private fun pushRealWifiInfo() {
        val info = readWifiInfo(this)
        val ssid = info.optString("ssid", "")
        val gw = info.optString("gatewayIp", "192.168.1.1")
        val js = "if(window.applyNativeWifiInfo){window.applyNativeWifiInfo(${JSONObject.quote(ssid)}, ${JSONObject.quote(gw)});}"
        runOnUiThread { webView.evaluateJavascript(js, null) }
    }

    private fun pushSecureCredentials() {
        if (!isUnlocked) return
        val obj = JSONObject().apply {
            put("model", securePrefs.getString("router_model", "") ?: "")
            put("ip", securePrefs.getString("gateway_ip", "") ?: "")
            put("username", securePrefs.getString("admin_user", "") ?: "")
            put("password", securePrefs.getString("admin_pass", "") ?: "")
        }
        val js = "if(window.applyNativeCredentials){window.applyNativeCredentials(${obj});}"
        runOnUiThread { webView.evaluateJavascript(js, null) }
    }

    private fun readWifiInfo(context: Context): JSONObject {
        val obj = JSONObject()
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val rawSsid = wm.connectionInfo?.ssid ?: ""
            val cleanSsid = rawSsid.removePrefix("\"").removeSuffix("\"")
            obj.put("ssid", if (cleanSsid == "<unknown ssid>") "" else cleanSsid)

            val gwInt = wm.dhcpInfo?.gateway ?: 0
            if (gwInt != 0) {
                val gwBytes = byteArrayOf(
                    (gwInt and 0xff).toByte(),
                    (gwInt shr 8 and 0xff).toByte(),
                    (gwInt shr 16 and 0xff).toByte(),
                    (gwInt shr 24 and 0xff).toByte()
                )
                obj.put("gatewayIp", InetAddress.getByAddress(gwBytes).hostAddress)
            } else {
                obj.put("gatewayIp", "192.168.1.1")
            }
        } catch (_: Exception) {
            obj.put("ssid", "")
            obj.put("gatewayIp", "192.168.1.1")
        }
        return obj
    }

    inner class AndroidBridge(private val ctx: Context) {
        @JavascriptInterface
        fun getWifiInfo(): String = readWifiInfo(ctx).toString()

        @JavascriptInterface
        fun saveSecureCredentials(model: String, ip: String, username: String, password: String): Boolean {
            if (!isUnlocked) return false
            securePrefs.edit()
                .putString("router_model", model)
                .putString("gateway_ip", ip)
                .putString("admin_user", username)
                .putString("admin_pass", password)
                .apply()
            return true
        }

        @JavascriptInterface
        fun clearSecureCredentials(): Boolean {
            if (!isUnlocked) return false
            securePrefs.edit().clear().apply()
            return true
        }

        @JavascriptInterface
        fun isVaultAvailable(): Boolean = true
    }
}
