package com.bitcoinwallet.app.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import com.bitcoinwallet.app.R
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.CaptureManager
import com.journeyapps.barcodescanner.DecoratedBarcodeView

/**
 * QR scanner with a clean square framing guide and no laser line — the library's
 * default viewfinder overlay is hidden and replaced by our own square frame.
 */
class SquareScanActivity : ComponentActivity() {

    private var capture: CaptureManager? = null
    private lateinit var barcodeView: DecoratedBarcodeView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_square_scan)

        barcodeView = findViewById(R.id.barcode_scanner)
        // Hide the library viewfinder (red laser + wide rectangle); we draw our
        // own square frame in the layout instead.
        for (i in 0 until barcodeView.childCount) {
            val child = barcodeView.getChildAt(i)
            if (child !is BarcodeView) child.visibility = View.GONE
        }

        capture = CaptureManager(this, barcodeView).also {
            it.initializeFromIntent(intent, savedInstanceState)
            it.decode()
        }
    }

    override fun onResume() {
        super.onResume()
        capture?.onResume()
    }

    override fun onPause() {
        super.onPause()
        capture?.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        capture?.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        capture?.onSaveInstanceState(outState)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return barcodeView.onKeyDown(keyCode, event) || super.onKeyDown(keyCode, event)
    }
}
