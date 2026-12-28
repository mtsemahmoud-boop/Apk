package com.venice.cardcheck

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.*
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {

    private lateinit var keyEt: EditText
    private lateinit var listEt: EditText
    private lateinit var rowsBox: LinearLayout
    private lateinit var statusTv: TextView
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button

    private val rows = mutableListOf<Row>()
    @Volatile private var stopFlag = false
    private var exportCsv = ""

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val prefs by lazy { getSharedPreferences("ccapp", MODE_PRIVATE) }

    data class Row(val num: String, val mm: String, val yy: String, val cvc: String,
                   var status: String = "pend", var msg: String = "", var label: TextView? = null)

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 40, 28, 28)
            setBackgroundColor(Color.WHITE)
        }

        root.addView(TextView(this).apply {
            text = "فاحص البطاقات"; textSize = 20f; setTextColor(Color.BLACK)
        })

        root.addView(TextView(this).apply {
            text = "مفتاح Stripe"; textSize = 12f; setTextColor(Color.GRAY)
            setPadding(0, 24, 0, 4)
        })

        keyEt = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "sk_live_... أو sk_test_..."
            setText(prefs.getString("key", ""))
            setTextColor(Color.BLACK); textSize = 13f
        }
        root.addView(keyEt)

        val testBtn = Button(this).apply { text = "اختبار الاتصال"; textSize = 12f }
        testBtn.setOnClickListener { testConnection() }
        root.addView(testBtn)

        statusTv = TextView(this).apply { textSize = 12f; setTextColor(Color.DKGRAY) }
        root.addView(statusTv)

        listEt = EditText(this).apply {
            hint = "بطاقة في كل سطر: رقم|شهر|سنة|CVC"
            minLines = 3; gravity = 3; textSize = 12f; setTextColor(Color.BLACK)
        }
        root.addView(listEt)

        val addBtn = Button(this).apply { text = "إضافة للقائمة"; textSize = 12f }
        addBtn.setOnClickListener { addLines(listEt.text.toString()); listEt.setText("") }
        root.addView(addBtn)

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startBtn = Button(this).apply { text = "بدء الفحص"; textSize = 12f }
        stopBtn = Button(this).apply { text = "إيقاف"; textSize = 12f; isEnabled = false }
        val clearBtn = Button(this).apply { text = "تفريغ"; textSize = 12f }
        val csvBtn = Button(this).apply { text = "CSV"; textSize = 12f }
        startBtn.setOnClickListener { start() }
        stopBtn.setOnClickListener { stopFlag = true }
        clearBtn.setOnClickListener { rows.clear(); rowsBox.removeAllViews(); statusTv.text = "" }
        csvBtn.setOnClickListener { export() }
        listOf(startBtn, stopBtn, clearBtn, csvBtn).forEach {
            bar.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(bar)

        val scroll = ScrollView(this)
        rowsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(rowsBox)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    private fun addLines(txt: String) {
        txt.lines().forEach { line ->
            val p = line.trim().split(Regex("[|,;\\t/=\\s]+")).filter { it.isNotEmpty() }
            if (p.size < 3) return@forEach
            val num = p[0].filter { it.isDigit() }
            if (num.length !in 13..19) return@forEach
            val mm = p[1].filter { it.isDigit() }.padStart(2, '0')
            var yy = p[2].filter { it.isDigit() }
            if (yy.length == 4) yy = yy.takeLast(2)
            val cvc = p.getOrNull(3)?.filter { it.isDigit() } ?: ""
            if (mm.isEmpty() || yy.isEmpty()) return@forEach
            val r = Row(num, mm, yy, cvc)
            rows.add(r)
            val tv = TextView(this).apply {
                textSize = 11f; setTextColor(Color.DKGRAY); setPadding(0, 6, 0, 6)
                text = "${num.take(6)}••${num.takeLast(4)}  ${mm}/${yy}  ⏳"
            }
            r.label = tv
            rowsBox.addView(tv)
        }
        statusTv.text = "${rows.size} بطاقة"
    }

    private fun req(path: String, params: Map<String, String>?, method: String = "POST"): Pair<Boolean, JSONObject> {
        val b = Request.Builder().url("https://api.stripe.com$path")
            .header("Authorization", "Bearer " + keyEt.text.toString().trim())
        if (method == "GET") b.get() else {
            val fb = FormBody.Builder()
            params?.forEach { (k, v) -> fb.add(k, v) }
            b.post(fb.build())
        }
        client.newCall(b.build()).execute().use { r ->
            return Pair(r.isSuccessful, JSONObject(r.body?.string() ?: "{}"))
        }
    }

    private fun classify(e: JSONObject): Pair<String, String> {
        val c = e.optString("code"); val d = e.optString("decline_code")
        return when {
            c == "incorrect_cvc" || d == "incorrect_cvc" -> "cvc" to ""
            c == "expired_card" || d == "expired_card" -> "expired" to ""
            c == "invalid_number" || c == "incorrect_number" -> "dead" to ""
            c == "authentication_required" -> "auth" to ""
            d == "insufficient_funds" -> "nofunds" to ""
            d in listOf("lost_card", "stolen_card", "pickup_card", "card_not_supported",
                "restricted_card", "transaction_not_allowed", "fraudulent") -> "dead" to d
            d.isNotEmpty() || c == "card_declined" -> "declined" to d
            else -> "unknown" to e.optString("message").take(80)
        }
    }

    private fun paint(r: Row) {
        val (txt, col) = when (r.status) {
            "live" -> "سارية" to Color.rgb(22, 163, 74)
            "nofunds" -> "سارية / رصيد صفر" to Color.rgb(217, 119, 6)
            "cvc" -> "سارية / CVC خطأ" to Color.rgb(147, 51, 234)
            "auth" -> "تحتاج 3DS" to Color.rgb(217, 119, 6)
            "dead" -> "ميتة" to Color.RED
            "expired" -> "منتهية" to Color.RED
            "declined" -> "مرفوضة" to Color.RED
            "run" -> "جاري…" to Color.rgb(37, 99, 235)
            else -> "غير معروف" to Color.GRAY
        }
        r.label?.post {
            r.label?.text = "${r.num.take(6)}••${r.num.takeLast(4)}  ${r.mm}/${r.yy}  $txt ${r.msg}"
            r.label?.setTextColor(col)
        }
    }

    private fun check(r: Row) {
        r.status = "run"; paint(r)
        val (ok1, pm) = try { req("/v1/payment_methods", mapOf(
            "type" to "card", "card[number]" to r.num, "card[exp_month]" to r.mm,
            "card[exp_year]" to r.yy, "card[cvc]" to r.cvc)) } catch (e: Exception) {
            r.status = "unknown"; r.msg = "شبكة"; paint(r); return }

        if (!ok1) {
            val (s, m) = classify(pm.optJSONObject("error") ?: JSONObject())
            r.status = s; r.msg = m; paint(r); return
        }
        val pmId = pm.optString("id")
        val (ok2, si) = req("/v1/setup_intents", mapOf(
            "confirm" to "true", "payment_method" to pmId,
            "error_on_requires_action" to "true", "usage" to "off_session"))

        if (!ok2) {
            val (s, m) = classify(si.optJSONObject("error") ?: JSONObject())
            r.status = s; r.msg = m; paint(r); return
        }
        when (si.optString("status")) {
            "requires_action" -> { r.status = "auth"; paint(r) }
            "succeeded" -> {
                val (_, g) = req("/v1/payment_methods/$pmId", null, "GET")
                val cvc = g.optJSONObject("card")?.optJSONObject("checks")?.optString("cvc_check")
                r.status = if (cvc == "fail") "cvc" else "live"
                paint(r)
            }
            else -> { r.status = "unknown"; r.msg = si.optString("status"); paint(r) }
        }
    }

    private fun start() {
        val key = keyEt.text.toString().trim()
        if (key.isEmpty()) { statusTv.text = "أضف المفتاح أولًا"; return }
        prefs.edit().putString("key", key).apply()

        startBtn.isEnabled = false; stopBtn.isEnabled = true; stopFlag = false
        val todo = rows.filter { it.status == "pend" || it.status == "run" }
        Thread {
            var done = 0
            for (r in todo) {
                if (stopFlag) break
                check(r)
                done++
                val d = done
                statusTv.post { statusTv.text = "$d/${todo.size}" }
                Thread.sleep(400)
            }
            startBtn.post { startBtn.isEnabled = true; stopBtn.isEnabled = false }
            val live = rows.count { it.status == "live" || it.status == "nofunds" || it.status == "cvc" }
            val dead = rows.count { it.status == "dead" || it.status == "declined" || it.status == "expired" }
            statusTv.post { statusTv.text = "انتهى — سارية: $live | ميتة: $dead" }
        }.start()
    }

    private fun testConnection() {
        statusTv.text = "جاري الاختبار…"
        Thread {
            try {
                val (ok, j) = req("/v1/balance", null, "GET")
                statusTv.post {
                    statusTv.text = if (ok)
                        "الاتصال يعمل — " + if (j.optBoolean("livemode")) "وضع حقيقي" else "وضع تجريبي"
                    else "فشل: " + (j.optJSONObject("error")?.optString("message") ?: "?")
                }
            } catch (e: Exception) {
                statusTv.post { statusTv.text = "فشل الشبكة: ${e.message}" }
            }
        }.start()
    }

    private fun export() {
        exportCsv = "number,exp,cvc,result,note\n" + rows.joinToString("\n") {
            "${it.num},${it.mm}/${it.yy},${it.cvc},${it.status},${it.msg}"
        }
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "results.csv")
        }
        @Suppress("DEPRECATION")
        startActivityForResult(i, 7)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 7 && res == RESULT_OK && data?.data != null) {
            contentResolver.openOutputStream(data.data!!)?.use { it.write(exportCsv.toByteArray()) }
            statusTv.text = "تم حفظ الملف"
        }
    }
}
