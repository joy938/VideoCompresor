package com.lite.videocompressor

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import java.util.Locale

class MainActivity : Activity() {

    private val REQ_PICK = 101
    private val selectedUris = ArrayList<Uri>()
    private var lastOutputUri: Uri? = null

    private lateinit var infoText: TextView
    private lateinit var estimateText: TextView
    private lateinit var statusText: TextView
    private lateinit var resultText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnStart: Button
    private lateinit var btnCancel: Button
    private lateinit var resultActionsLayout: LinearLayout
    private lateinit var presetGroup: RadioGroup
    private lateinit var customLayout: LinearLayout
    private lateinit var resSpinner: Spinner
    private lateinit var bitrateSeek: SeekBar
    private lateinit var bitrateLabel: TextView
    private lateinit var hevcSwitch: Switch
    private lateinit var audioSpinner: Spinner

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val status = intent?.getStringExtra("status") ?: return
            val pct = intent.getIntExtra("progress", 0)
            val msg = intent.getStringExtra("message") ?: ""
            progressBar.progress = pct
            statusText.text = msg

            when (status) {
                "PROGRESS" -> {
                    btnStart.isEnabled = false
                    btnCancel.visibility = View.VISIBLE
                    resultActionsLayout.visibility = View.GONE
                }
                "CANCELLED" -> {
                    btnStart.isEnabled = true
                    btnCancel.visibility = View.GONE
                }
                "DONE" -> {
                    btnStart.isEnabled = true
                    btnCancel.visibility = View.GONE
                    val orig = intent.getLongExtra("origBytes", 0)
                    val out = intent.getLongExtra("outBytes", 0)
                    val codec = intent.getStringExtra("codec") ?: ""
                    val outUriStr = intent.getStringExtra("outUri")
                    lastOutputUri = outUriStr?.let { Uri.parse(it) }

                    val savedPct = if (orig > 0) ((orig - out) * 100.0 / orig) else 0.0
                    resultText.text = String.format(
                        Locale.US,
                        "Original: %s → Compressed: %s\nSaved: %.1f%% (%s)",
                        formatSize(orig), formatSize(out), savedPct, codec
                    )
                    resultActionsLayout.visibility = if (lastOutputUri != null) View.VISIBLE else View.GONE
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestAppPermissions()
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(CompressService.ACTION_UPDATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(updateReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(updateReceiver, filter)
        }
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(updateReceiver) } catch (_: Exception) {}
    }

    private fun requestAppPermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        val need = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 200)
    }

    private fun cardBg(colorHex: String = "#121212"): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = 24f
        }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.BLACK) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 48, 40, 48)
        }
        scroll.addView(root)

        val title = TextView(this).apply {
            text = "Video Compressor"
            textSize = 24f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
        }
        val subtitle = TextView(this).apply {
            text = "Offline • Hardware Accelerated • For Drive Backup"
            textSize = 13f
            setTextColor(Color.parseColor("#9E9E9E"))
            setPadding(0, 4, 0, 28)
        }
        root.addView(title)
        root.addView(subtitle)

        val pickCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(32, 32, 32, 32)
        }
        val btnPick = Button(this).apply {
            text = "Select Video(s) — Batch Supported"
            setBackgroundColor(Color.parseColor("#00E676"))
            setTextColor(Color.BLACK)
            setOnClickListener { pickVideos() }
        }
        infoText = TextView(this).apply {
            text = "No video selected"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(0, 18, 0, 6)
        }
        estimateText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#00E676"))
            textSize = 13f
        }
        pickCard.addView(btnPick)
        pickCard.addView(infoText)
        pickCard.addView(estimateText)
        root.addView(pickCard, lpBottom(24))

        val settingsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(32, 28, 32, 28)
        }
        val settingsTitle = TextView(this).apply {
            text = "Compression Preset"
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            textSize = 15f
            setPadding(0, 0, 0, 12)
        }
        settingsCard.addView(settingsTitle)

        presetGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            listOf(
                "High Quality (Best for Drive)" to 1,
                "Balanced (Recommended)" to 2,
                "Small Size (480p)" to 3,
                "Custom Mode" to 4
            ).forEach { (label, id) ->
                addView(RadioButton(this@MainActivity).apply {
                    text = label
                    this.id = id
                    setTextColor(Color.WHITE)
                })
            }
            check(1)
            setOnCheckedChangeListener { _, checkedId ->
                customLayout.visibility = if (checkedId == 4) View.VISIBLE else View.GONE
                updateEstimate()
            }
        }
        settingsCard.addView(presetGroup)

        customLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, 16, 0, 0)
        }
        resSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, arrayOf("Original", "1080p", "720p", "480p"))
        }
        bitrateLabel = TextView(this).apply {
            text = "Target Bitrate: 2.5 Mbps"
            setTextColor(Color.LTGRAY)
            setPadding(0, 12, 0, 4)
        }
        bitrateSeek = SeekBar(this).apply {
            max = 95
            progress = 20
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, p: Int, fromUser: Boolean) {
                    val mbps = 0.5 + (p * 0.1)
                    bitrateLabel.text = String.format(Locale.US, "Target Bitrate: %.1f Mbps", mbps)
                    updateEstimate()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        customLayout.addView(TextView(this).apply { text = "Resolution:"; setTextColor(Color.LTGRAY) })
        customLayout.addView(resSpinner)
        customLayout.addView(bitrateLabel)
        customLayout.addView(bitrateSeek)
        settingsCard.addView(customLayout)

        hevcSwitch = Switch(this).apply {
            text = "Use H.265 / HEVC (Smaller Size)"
            isChecked = VideoCompressorEngine.isHevcEncoderAvailable()
            setTextColor(Color.WHITE)
            setPadding(0, 20, 0, 12)
            setOnCheckedChangeListener { _, _ -> updateEstimate() }
        }
        settingsCard.addView(hevcSwitch)

        settingsCard.addView(TextView(this).apply { text = "Audio:"; setTextColor(Color.LTGRAY) })
        audioSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, arrayOf("Keep Original Audio", "Compress AAC", "Mute (No Audio)"))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) { updateEstimate() }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        settingsCard.addView(audioSpinner)
        root.addView(settingsCard, lpBottom(24))

        btnStart = Button(this).apply {
            text = "Start Compression"
            setBackgroundColor(Color.parseColor("#00E676"))
            setTextColor(Color.BLACK)
            setOnClickListener { startCompression() }
        }
        btnCancel = Button(this).apply {
            text = "Cancel"
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#CF6679"))
            setTextColor(Color.BLACK)
            setOnClickListener {
                startService(Intent(this@MainActivity, CompressService::class.java).apply {
                    action = CompressService.ACTION_CANCEL
                })
            }
        }
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            setPadding(0, 24, 0, 8)
        }
        statusText = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }
        resultText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#00E676"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 12)
        }

        root.addView(btnStart, lpBottom(12))
        root.addView(btnCancel, lpBottom(12))
        root.addView(progressBar)
        root.addView(statusText)
        root.addView(resultText)

        resultActionsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val btnPlay = Button(this).apply {
            text = "Play"
            setOnClickListener {
                lastOutputUri?.let {
                    startActivity(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(it, "video/mp4")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    })
                }
            }
        }
        val btnShare = Button(this).apply {
            text = "Share to Drive"
            setOnClickListener {
                lastOutputUri?.let {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "video/mp4"
                        putExtra(Intent.EXTRA_STREAM, it)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, "Upload to Google Drive"))
                }
            }
        }
        resultActionsLayout.addView(btnPlay)
        resultActionsLayout.addView(btnShare)
        root.addView(resultActionsLayout)

        return scroll
    }

    private fun lpBottom(dp: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp }

    private fun pickVideos() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "video/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(intent, REQ_PICK)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data != null) {
            selectedUris.clear()
            data.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) selectedUris.add(clip.getItemAt(i).uri)
            } ?: data.data?.let { selectedUris.add(it) }

            if (selectedUris.isNotEmpty()) {
                val totalBytes = selectedUris.sumOf { VideoCompressorEngine.getVideoInfo(this, it).sizeBytes }
                infoText.text = "Selected: ${selectedUris.size} video(s) • Total ${formatSize(totalBytes)}"
                updateEstimate()
            }
        }
    }

    private fun currentConfig(): CompressConfig {
        val hevc = hevcSwitch.isChecked
        val audio = AudioMode.values()[audioSpinner.selectedItemPosition]
        return when (presetGroup.checkedRadioButtonId) {
            1 -> CompressConfig(hevc, 0, 3_500_000, audio)
            2 -> CompressConfig(hevc, 720, 2_000_000, audio)
            3 -> CompressConfig(hevc, 480, 1_000_000, audio)
            else -> {
                val h = when (resSpinner.selectedItemPosition) {
                    1 -> 1080
                    2 -> 720
                    3 -> 480
                    else -> 0
                }
                val bps = ((0.5 + bitrateSeek.progress * 0.1) * 1_000_000).toInt()
                CompressConfig(hevc, h, bps, audio)
            }
        }
    }

    private fun updateEstimate() {
        if (selectedUris.isEmpty()) return
        val cfg = currentConfig()
        val totalEst = selectedUris.sumOf {
            VideoCompressorEngine.estimateOutputBytes(VideoCompressorEngine.getVideoInfo(this, it), cfg)
        }
        estimateText.text = "Estimated output size: ~${formatSize(totalEst)}"
    }

    private fun startCompression() {
        if (selectedUris.isEmpty()) {
            Toast.makeText(this, "Please select at least 1 video", Toast.LENGTH_SHORT).show()
            return
        }
        val cfg = currentConfig()
        val intent = Intent(this, CompressService::class.java).apply {
            action = CompressService.ACTION_START
            putStringArrayListExtra("uris", ArrayList(selectedUris.map { it.toString() }))
            putExtra("hevc", cfg.useHevc)
            putExtra("maxHeight", cfg.maxHeight)
            putExtra("bitrate", cfg.videoBitrateBps)
            putExtra("audioMode", cfg.audioMode.ordinal)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    private fun formatSize(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MB", mb)
    }
}
