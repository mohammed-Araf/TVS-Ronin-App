package dev.ronindash

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import java.io.File
import kotlin.math.abs

/**
 * Google Maps' navigation notification no longer says "turn left" (ride 2026-11-27: title = "90 m", text = the road name
 * only); the direction is only in its arrow picture (the large icon). This reads the arrow:
 *
 *  - draws the icon at 32×32 and finds the arrow pixels (bright = the path you take; faded = roads you don't take);
 *  - a known picture (same 16×16 shape) is looked up first: [KNOWN] is filled in from saved icons as they are checked;
 *  - otherwise by shape: a closed ring = roundabout (or the destination pin when a dot floats inside it); two legs at the
 *    bottom with the top off to one side = U-turn; top above the stem = straight; else the side the top leans to, and a
 *    flat square-corner head = slight / keep / fork, a sideways chevron head = a full turn.
 *
 * Every new picture is saved once to files/notes/maps_icons/<hash>.png with what we guessed, so the guesses can be checked
 * against what Maps showed and fixed. The rider never sees any of this.
 */
object MapsIcon {
    /**
     * Shape hash → direction, checked by eye against the pictures saved on the 2026-11-30 ride (Bengaluru, Pixel-density
     * Xiaomi). Before 0.6.15 the forks, slight turns, U-turn, roundabouts and pins in here were all read wrong.
     */
    private val KNOWN = mapOf(
        "63b85bb6" to Dir.STRAIGHT, "7840f696" to Dir.STRAIGHT, "c39bf33b" to Dir.STRAIGHT,     // head / straight / merge
        "6d1c8590" to Dir.LEFT, "30767e9a" to Dir.RIGHT,
        "e716b3cd" to Dir.SLIGHT_LEFT, "bc0a328a" to Dir.SLIGHT_RIGHT,
        "0816e3a9" to Dir.SLIGHT_LEFT, "c30cb311" to Dir.SLIGHT_RIGHT,                           // fork: keep left / right
        "4d34a0d3" to Dir.UTURN,
        "42289fb7" to Dir.ROUNDABOUT, "78f7a2bf" to Dir.ROUNDABOUT, "58d49baf" to Dir.ROUNDABOUT,
        "f8ca4ea0" to Dir.ARRIVE, "50f96edd" to Dir.ARRIVE,                                      // destination pin
    )

    private val saved = HashSet<String>()

    data class Read(val dir: Dir, val hash: String, val dx: Float, val note: String)

    fun read(ctx: Context, n: Notification, title: String, text: String): Read? {
        val bmp = bitmap(ctx, n) ?: return null
        val r = classify(bmp) ?: return null
        save(ctx, bmp, r, title, text)
        return r
    }

    private fun bitmap(ctx: Context, n: Notification): Bitmap? = try {
        val d = n.getLargeIcon()?.loadDrawable(ctx)
            ?: (n.extras.get(Notification.EXTRA_LARGE_ICON) as? Bitmap)?.let { android.graphics.drawable.BitmapDrawable(ctx.resources, it) }
        d?.let {
            val b = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            it.setBounds(0, 0, 32, 32); it.draw(Canvas(b)); b
        }
    } catch (_: Exception) { null }

    fun classify(b: Bitmap): Read? {
        val w = b.width; val h = b.height
        val bg = b.getPixel(0, 0)
        val clear = Color.alpha(bg) < 40
        // minA 140 = the bright path you take; 40 also takes the faded paths Maps draws for the roads you don't take
        fun fg(x: Int, y: Int, minA: Int): Boolean {
            val p = b.getPixel(x, y)
            val a = Color.alpha(p)
            if (clear) return a > minA                                                    // arrow on transparent
            val d = abs(Color.red(p) - Color.red(bg)) + abs(Color.green(p) - Color.green(bg)) + abs(Color.blue(p) - Color.blue(bg))
            return a > 140 && d > (if (minA > 100) 120 else 40)                           // arrow on a colour
        }
        val m = Array(h) { y -> BooleanArray(w) { x -> fg(x, y, 140) } }
        val faint = Array(h) { y -> BooleanArray(w) { x -> fg(x, y, 40) } }
        var x0 = w; var x1 = -1; var y0 = h; var y1 = -1; var count = 0
        for (y in 0 until h) for (x in 0 until w) if (m[y][x]) { count++; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
        if (count < 20 || x1 - x0 < 3 || y1 - y0 < 3) return null
        val bw = (x1 - x0 + 1).toFloat(); val bh = (y1 - y0 + 1).toFloat()
        fun cx(ya: Int, yb: Int): Float? {
            var sx = 0f; var n = 0
            for (y in ya..yb) for (x in x0..x1) if (m[y][x]) { sx += x; n++ }
            return if (n == 0) null else sx / n
        }
        val third = ((y1 - y0) / 3).coerceAtLeast(1)
        val stem = cx(y1 - third / 2, y1) ?: return null                                // bottom: where the stem starts
        val top = cx(y0, y0 + third) ?: return null                                     // top: where the arrow ends up
        val mid = cx(y0 + third, y1 - third) ?: stem
        val dx = (top - stem) / bw                                                       // − = left, + = right
        val midDx = (mid - stem) / bw

        // Background not reachable from the edge = a hole: a roundabout's ring or the inside of the destination pin.
        val outside = Array(h) { BooleanArray(w) }
        val st = ArrayDeque<Int>()
        for (x in 0 until w) { st += x; st += (h - 1) * w + x }
        for (y in 0 until h) { st += y * w; st += y * w + w - 1 }
        while (st.isNotEmpty()) {
            val i = st.removeLast(); val x = i % w; val y = i / w
            if (outside[y][x] || faint[y][x]) continue
            outside[y][x] = true
            if (x > 0) st += i - 1; if (x < w - 1) st += i + 1; if (y > 0) st += i - w; if (y < h - 1) st += i + w
        }
        var holes = 0
        for (y in 0 until h) for (x in 0 until w) if (!faint[y][x] && !outside[y][x]) holes++
        // The pin has a dot floating in its hole: a small bright piece whose every neighbour is hole.
        var island = false
        if (holes > 0) {
            val seen = Array(h) { BooleanArray(w) }
            for (sy in 0 until h) for (sx in 0 until w) {
                if (!m[sy][sx] || seen[sy][sx]) continue
                var size = 0; var touchesOutside = false; var touchesHole = false
                st.clear(); st += sy * w + sx
                while (st.isNotEmpty()) {
                    val i = st.removeLast(); val x = i % w; val y = i / w
                    if (!m[y][x]) { if (outside[y][x]) touchesOutside = true else touchesHole = true; continue }
                    if (seen[y][x]) continue
                    seen[y][x] = true; size++
                    if (x > 0) st += i - 1; if (x < w - 1) st += i + 1; if (y > 0) st += i - w; if (y < h - 1) st += i + w
                }
                if (touchesHole && !touchesOutside && size < count / 4) island = true
            }
        }
        // Separate pieces along the bottom: two legs = a merge (top centred) or a U-turn (top off to one side).
        var legs = 0; var prev = false
        for (x in x0..x1) {
            var on = false
            for (y in (y1 - third / 2)..y1) if (m[y][x]) { on = true; break }
            if (on && !prev) legs++
            prev = on
        }
        // Width of the top two rows. Maps draws a slight / keep / fork arrow with a square corner as its head, so its top
        // edge is a long flat bar; a full turn's head is a chevron pointing sideways and only its tip is at the top.
        var tx0 = x1; var tx1 = x0
        for (y in y0..minOf(y0 + 1, y1)) for (x in x0..x1) if (m[y][x]) { if (x < tx0) tx0 = x; if (x > tx1) tx1 = x }
        val topW = (tx1 - tx0 + 1) / bw

        val hash = hash(m, x0, y0, bw, bh)
        val note = "top %.2f mid %.2f topW %.2f holes %d%s legs %d".format(dx, midDx, topW, holes, if (island) "+dot" else "", legs)
        KNOWN[hash]?.let { return Read(it, hash, dx, "known, $note") }
        val dir = when {
            holes > 0 -> if (island) Dir.ARRIVE else Dir.ROUNDABOUT
            legs >= 2 && abs(dx) >= .08 -> Dir.UTURN
            abs(dx) < .08 && abs(midDx) < .08 -> Dir.STRAIGHT
            // the top is centred but the middle bulges out: not something to guess
            abs(dx) < .08 -> Dir.UNKNOWN
            dx < 0 -> if (topW > .5) Dir.SLIGHT_LEFT else Dir.LEFT
            else -> if (topW > .5) Dir.SLIGHT_RIGHT else Dir.RIGHT
        }
        return Read(dir, hash, dx, note)
    }

    /** 16×16 shape of the arrow, scaled to its own box, as hex: the same picture always gives the same hash. */
    private fun hash(m: Array<BooleanArray>, x0: Int, y0: Int, bw: Float, bh: Float): String {
        val sb = StringBuilder()
        for (gy in 0 until 16) {
            var row = 0
            for (gx in 0 until 16) {
                val x = (x0 + (gx + .5f) * bw / 16).toInt().coerceIn(0, m[0].size - 1)
                val y = (y0 + (gy + .5f) * bh / 16).toInt().coerceIn(0, m.size - 1)
                if (m[y][x]) row = row or (1 shl gx)
            }
            sb.append("%04x".format(row))
        }
        return Integer.toHexString(sb.toString().hashCode()).padStart(8, '0')
    }

    private fun save(ctx: Context, b: Bitmap, r: Read, title: String, text: String) {
        if (!saved.add(r.hash)) return
        try {
            val dir = File(ctx.getExternalFilesDir(null), "notes/maps_icons").apply { mkdirs() }
            val f = File(dir, "${r.hash}.png")
            if (!f.exists()) {
                f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                File(dir, "icons.tsv").appendText("${r.hash}\t${r.dir}\t${r.note}\t$title\t$text\n")
                Bike.log("[maps] new arrow picture ${r.hash}: read as ${r.dir} (${r.note})")
            }
        } catch (_: Exception) {}
    }
}
