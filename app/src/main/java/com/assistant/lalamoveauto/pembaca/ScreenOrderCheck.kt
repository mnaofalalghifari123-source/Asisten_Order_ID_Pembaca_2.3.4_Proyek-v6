package com.assistant.lalamoveauto.pembaca

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.util.Locale

/**
 * Membaca layar Lalamove Driver (via AccessibilityNodeInfo atau XML uiautomator dari Shizuku),
 * mengurai kartu order, lalu mencocokkannya dengan filter pengguna, termasuk filter Orderan Searah.
 */
object ScreenOrderCheck {

    private const val MAX_NODES = 2500
    private const val MAX_DEPTH = 80

    // ---------------------------------------------------------------------------------------------
    // Regex (semua memakai raw string)
    // ---------------------------------------------------------------------------------------------

    private val rupiahRegex = Regex("""(?:rp\.?\s*)([0-9]{1,3}(?:[.,][0-9]{3})+|[0-9]{4,7})""", RegexOption.IGNORE_CASE)
    private val kmRegex = Regex("""([0-9]+(?:[.,][0-9]+)?)\s*km""", RegexOption.IGNORE_CASE)
    private val meterRegex = Regex("""([0-9]+)\s*m(?![a-z])""", RegexOption.IGNORE_CASE)
    private val boundsRegex = Regex("""\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")
    private val clockRegex = Regex("""(?<!\d)\d{1,2}:\d{2}(?!\d)""")
    private val timeWordRegex = Regex(
        """(?<!\p{L})(?:menit|mnt|jam|detik|hari ini|besok|lusa|kemarin|sekarang|segera)(?!\p{L})""",
        RegexOption.IGNORE_CASE
    )
    private val acceptBoundaryRegex = Regex(
        """(?<!\p{L})(?:ambil|terima|accept|geser)(?!\p{L})""",
        RegexOption.IGNORE_CASE
    )
    private val addressTokenRegex = Regex(
        """(?<!\p{L})(?:jl|jln|jalan|gg|gang|kec|kecamatan|kel|kelurahan|kab|kabupaten|kota|kav|kavling|blok|komplek|kompleks|komp|perum|perumahan|ruko|desa|dusun|rt|rw|no|nomor|kp|kampung|cluster|apartemen|apt|tower|gedung|graha|plaza|mall|pasar|stasiun|terminal|bandara|pelabuhan|tol)(?!\p{L})""",
        RegexOption.IGNORE_CASE
    )
    private val letterRegex = Regex("""\p{L}""")
    private val wordRegex = Regex("""\p{L}+""")
    private val whitespaceRegex = Regex("""\s+""")
    private val nonAlphaNumRegex = Regex("""[^\p{L}\p{N}]+""")

    // Dipertahankan dari v5 sebagai cadangan terakhir pencarian tombol terima.
    private val acceptKeywords = listOf(
        "ambil order", "terima order", "ambil", "terima", "accept", "geser"
    )

    // ---------------------------------------------------------------------------------------------
    // Kosakata untuk deteksi alamat tujuan (Orderan Searah)
    // ---------------------------------------------------------------------------------------------

    private val destinationLabels: Set<String> = hashSetOf(
        "tujuan", "lokasi tujuan", "alamat tujuan", "titik tujuan", "tujuan akhir", "tujuan pengiriman",
        "antar", "antar ke", "lokasi antar", "alamat antar", "titik antar",
        "pengantaran", "lokasi pengantaran", "alamat pengantaran", "titik pengantaran",
        "drop off", "drop-off", "dropoff", "lokasi drop off", "titik drop off", "drop-off location",
        "alamat penerima", "lokasi penerima",
        "kirim ke", "dikirim ke", "destination", "delivery location"
    )

    private val pickupLabels: Set<String> = hashSetOf(
        "jemput", "lokasi jemput", "alamat jemput", "titik jemput",
        "penjemputan", "lokasi penjemputan", "alamat penjemputan", "titik penjemputan",
        "pengambilan", "lokasi pengambilan", "alamat pengambilan",
        "pick up", "pick-up", "pickup location", "pick-up location",
        "pengirim", "alamat pengirim", "lokasi pengirim",
        "asal", "lokasi asal", "alamat asal", "origin"
    )

    private val destinationPrefixPhrases = listOf(
        "antar ke ", "kirim ke ", "dikirim ke ", "tujuan ke ", "menuju "
    )

    private val destinationIdTokens = listOf(
        "drop", "dest", "deliver", "receiver", "recipient", "consignee", "tujuan",
        "toaddr", "to_addr", "endaddr", "end_addr", "laststop", "last_stop"
    )
    private val pickupIdTokens = listOf(
        "pick", "sender", "origin", "from", "start", "jemput", "firststop", "first_stop"
    )
    private val genericAddressIdTokens = listOf(
        "address", "addr", "alamat", "location", "lokasi", "place", "poi", "stop", "waypoint", "route"
    )

    private val nonPlaceWords: Set<String> = hashSetOf(
        "pesanan", "order", "orderan", "detail", "rincian", "rute", "lihat", "peta", "map", "navigasi",
        "biaya", "tarif", "harga", "total", "ongkos", "ongkir", "tip", "bonus", "insentif", "promo", "diskon", "poin",
        "pembayaran", "bayar", "tunai", "cash", "nontunai", "dompet", "wallet", "saldo", "qris", "korporat", "corporate",
        "layanan", "prioritas", "priority", "reguler", "regular", "pooling", "ekspres", "express", "kilat",
        "motor", "mobil", "van", "pickup", "truk", "truck", "bak", "box", "engkel", "sedan", "mpv", "armada",
        "barang", "berat", "ukuran", "dimensi", "catatan", "keterangan", "instruksi", "foto", "bukti",
        "chat", "pesan", "telepon", "hubungi", "panggil",
        "ambil", "terima", "tolak", "lewati", "geser", "accept", "batal", "batalkan", "kembali", "tutup", "lanjut", "konfirmasi",
        "segera", "sekarang", "nanti", "hari", "besok", "lusa", "jadwal", "terjadwal", "menit", "jam", "detik", "waktu", "estimasi", "jarak",
        "online", "offline", "aktif", "beranda", "riwayat", "akun", "profil", "bantuan", "pengaturan", "notifikasi",
        "halo", "selamat", "pagi", "siang", "sore", "malam",
        "jemput", "penjemputan", "antar", "pengantaran", "tujuan", "penerima", "pengirim", "lokasi", "alamat", "titik",
        "stop", "pemberhentian"
    )

    // ---------------------------------------------------------------------------------------------
    // Struktur snapshot layar
    // ---------------------------------------------------------------------------------------------

    private class UiNode(
        val text: String,
        val viewId: String,
        val bounds: Rect?,
        val clickable: Boolean,
        val parent: UiNode?
    ) {
        val lower: String = text.lowercase(Locale.ROOT)
        var order = 0
        var endOrder = 0
        var hasPrice = false
        var hasDistance = false
        var subtreePrice = false
        var subtreeDistance = false
    }

    private class Snapshot(val root: UiNode, val nodes: List<UiNode>)

    private class DestinationInfo(val texts: List<String>, val source: String)

    private class InlineLabel(val value: String, val isDestination: Boolean)

    // ---------------------------------------------------------------------------------------------
    // API publik
    // ---------------------------------------------------------------------------------------------

    fun analyzeAccessibility(
        root: AccessibilityNodeInfo?,
        rules: OrderRules,
        shizuku: IShizukuReaderService?
    ): OrderEvaluation {
        if (root == null) return OrderEvaluation.NoOrderVisible(0)
        val snapshot = try {
            snapshotFromAccessibility(root)
        } catch (_: Throwable) {
            null
        } ?: return OrderEvaluation.NoOrderVisible(0)
        return analyze(snapshot, rules, shizuku)
    }

    fun analyzeXml(
        xmlContent: String,
        rules: OrderRules,
        shizuku: IShizukuReaderService?
    ): OrderEvaluation {
        val snapshot = snapshotFromXml(xmlContent) ?: return OrderEvaluation.NoOrderVisible(0)
        return analyze(snapshot, rules, shizuku)
    }

    /** Kompatibilitas v5: mengembalikan order hanya bila cocok. */
    fun evaluateFromAccessibility(
        root: AccessibilityNodeInfo?,
        rules: OrderRules,
        shizuku: IShizukuReaderService?
    ): ParsedOrder? = (analyzeAccessibility(root, rules, shizuku) as? OrderEvaluation.Matched)?.order

    /** Kompatibilitas v5: mengembalikan order hanya bila cocok. */
    fun evaluateFromXml(
        xmlContent: String,
        rules: OrderRules,
        shizuku: IShizukuReaderService?
    ): ParsedOrder? = (analyzeXml(xmlContent, rules, shizuku) as? OrderEvaluation.Matched)?.order

    fun matchesRules(order: ParsedOrder, rules: OrderRules): Boolean =
        rejectionReason(order, rules) == null

    /** @return null bila order lolos semua filter, atau alasan penolakan yang mudah dibaca. */
    fun rejectionReason(order: ParsedOrder, rules: OrderRules): String? =
        rejectionReason(order, rules, checkPayment = true)

    /**
     * Pencocokan Orderan Searah: true bila minimal satu teks tujuan mengandung minimal satu kata kunci
     * (tanpa membedakan huruf besar/kecil; "Pondok Gede" juga cocok dengan "Pondokgede").
     */
    fun matchesSearah(destinationTexts: List<String>, keywords: List<String>): Boolean {
        if (destinationTexts.isEmpty() || keywords.isEmpty()) return false
        val normalizedDestinations = destinationTexts.map { normalizeForMatch(it) }
        val compactDestinations = normalizedDestinations.map { it.replace(" ", "") }
        for (keyword in keywords) {
            val normalizedKeyword = normalizeForMatch(keyword)
            if (normalizedKeyword.isEmpty()) continue
            if (normalizedDestinations.any { it.contains(normalizedKeyword) }) return true
            val compactKeyword = normalizedKeyword.replace(" ", "")
            if (compactKeyword.length >= 3 && compactDestinations.any { it.contains(compactKeyword) }) return true
        }
        return false
    }

    // ---------------------------------------------------------------------------------------------
    // Analisis utama
    // ---------------------------------------------------------------------------------------------

    private fun analyze(
        snapshot: Snapshot,
        rules: OrderRules,
        shizuku: IShizukuReaderService?
    ): OrderEvaluation {
        val textNodes = snapshot.nodes.filter { it.text.isNotEmpty() }
        if (textNodes.isEmpty()) return OrderEvaluation.NoOrderVisible(0)
        val readable = textNodes.size

        val acceptNode = findAcceptNode(textNodes) ?: return OrderEvaluation.NoOrderVisible(readable)
        val targetRect = acceptNode.bounds ?: return OrderEvaluation.NoOrderVisible(readable)

        // Batasi pembacaan ke kartu order milik tombol terima (bila layar berisi banyak kartu).
        val scope = findOrderScope(acceptNode) ?: snapshot.root
        val scopeTextNodes = snapshot.nodes
            .subList(scope.order, scope.endOrder)
            .filter { it.text.isNotEmpty() }
        if (scopeTextNodes.isEmpty()) return OrderEvaluation.NoOrderVisible(readable)

        val fullText = scopeTextNodes.joinToString(" | ") { it.text }
        val lowerFull = fullText.lowercase(Locale.ROOT)

        val fareRupiah = rupiahRegex.findAll(fullText)
            .mapNotNull { match -> match.groupValues[1].replace(".", "").replace(",", "").toIntOrNull() }
            .maxOrNull()
            ?: return OrderEvaluation.NoOrderVisible(readable)

        val distancesKm = ArrayList<Float>()
        kmRegex.findAll(fullText).forEach { match ->
            match.groupValues[1].replace(",", ".").toFloatOrNull()?.let { distancesKm.add(it) }
        }
        meterRegex.findAll(fullText).forEach { match ->
            match.groupValues[1].toFloatOrNull()?.let { meters ->
                if (meters in 50f..999f) distancesKm.add(meters / 1000f)
            }
        }

        val pickupDistanceKm: Float
        val deliveryDistanceKm: Float
        when {
            distancesKm.size >= 2 -> {
                pickupDistanceKm = distancesKm[0]
                deliveryDistanceKm = distancesKm[1]
            }
            distancesKm.size == 1 -> {
                pickupDistanceKm = 1.0f
                deliveryDistanceKm = distancesKm[0]
            }
            else -> return OrderEvaluation.NoOrderVisible(readable)
        }

        val destination = extractDestinations(scopeTextNodes)

        var order = ParsedOrder(
            fareRupiah = fareRupiah,
            pickupDistanceKm = pickupDistanceKm,
            deliveryDistanceKm = deliveryDistanceKm,
            isCash = PaymentClassifier.classifyFromText(lowerFull),
            serviceTier = ServiceAndFleetClassifier.detectServiceTier(lowerFull),
            vehicleType = ServiceAndFleetClassifier.detectVehicleType(lowerFull),
            actionRect = Rect(targetRect),
            summary = "",
            destinationTexts = destination.texts,
            destinationSource = destination.source
        )

        // Cek semua filter selain pembayaran lebih dulu, supaya screencap Shizuku (mahal)
        // hanya dipakai bila benar-benar dibutuhkan.
        val earlyReason = rejectionReason(order, rules, checkPayment = false)
        if (earlyReason != null) {
            return OrderEvaluation.Rejected(order.copy(summary = buildSummary(order)), earlyReason)
        }

        if (order.isCash == null && rules.paymentFilter != PaymentFilter.ALL) {
            val cardBounds = scopeTextNodes.firstOrNull { it.hasPrice && it.bounds != null }?.bounds
            val fromColor = PaymentClassifier.classifyFromColor(cardBounds, shizuku)
            if (fromColor != null) {
                order = order.copy(isCash = fromColor)
            }
        }

        order = order.copy(summary = buildSummary(order))
        val paymentReason = paymentRejection(order, rules)
        return if (paymentReason == null) {
            OrderEvaluation.Matched(order)
        } else {
            OrderEvaluation.Rejected(order, paymentReason)
        }
    }

    private fun rejectionReason(order: ParsedOrder, rules: OrderRules, checkPayment: Boolean): String? {
        if (order.fareRupiah < rules.minFareRupiah) {
            return "Tarif Rp${order.fareRupiah} di bawah minimal Rp${rules.minFareRupiah}"
        }
        if (order.pickupDistanceKm > rules.maxPickupDistanceKm) {
            return "Jarak jemput ${formatKm(order.pickupDistanceKm)} km melebihi ${formatKm(rules.maxPickupDistanceKm)} km"
        }
        if (order.deliveryDistanceKm < rules.minDeliveryDistanceKm ||
            order.deliveryDistanceKm > rules.maxDeliveryDistanceKm
        ) {
            return "Jarak antar ${formatKm(order.deliveryDistanceKm)} km di luar " +
                "${formatKm(rules.minDeliveryDistanceKm)}–${formatKm(rules.maxDeliveryDistanceKm)} km"
        }
        if (checkPayment) {
            paymentRejection(order, rules)?.let { return it }
        }
        if (!ServiceAndFleetClassifier.matchesServiceTier(order.serviceTier, rules.serviceTierFilter)) {
            return "Layanan ${order.serviceTier.name} tidak sesuai filter ${rules.serviceTierFilter.label}"
        }
        if (!ServiceAndFleetClassifier.matchesVehicle(order.vehicleType, rules.vehicleFilter)) {
            return "Armada ${order.vehicleType.name} tidak sesuai filter ${rules.vehicleFilter.label}"
        }
        return searahRejection(order, rules)
    }

    private fun paymentRejection(order: ParsedOrder, rules: OrderRules): String? {
        if (PaymentClassifier.matches(order.isCash, rules.paymentFilter)) return null
        val detected = when (order.isCash) {
            true -> "Tunai"
            false -> "Non-Tunai"
            null -> "tidak terbaca"
        }
        return "Pembayaran $detected tidak sesuai filter ${rules.paymentFilter.label}"
    }

    /**
     * Filter Orderan Searah: aktif bila saklar ON dan daftar kata kunci tidak kosong.
     * Order hanya diambil bila teks alamat/lokasi TUJUAN mengandung minimal satu kata kunci.
     */
    private fun searahRejection(order: ParsedOrder, rules: OrderRules): String? {
        if (!rules.isSearahActive) return null
        if (order.destinationTexts.isEmpty()) {
            return "Filter searah: alamat tujuan tidak terbaca (${order.destinationSource})"
        }
        if (matchesSearah(order.destinationTexts, rules.searahKeywords)) return null
        return "Tujuan \"${shorten(order.destinationTexts.first(), 48)}\" tidak searah"
    }

    private fun buildSummary(order: ParsedOrder): String {
        val paymentLabel = when (order.isCash) {
            true -> "Tunai"
            false -> "Non-Tunai"
            null -> "?"
        }
        val base = "Rp${order.fareRupiah} | Jemput ${formatKm(order.pickupDistanceKm)}km | " +
            "Antar ${formatKm(order.deliveryDistanceKm)}km | $paymentLabel | " +
            "${order.serviceTier.name} | ${order.vehicleType.name}"
        val destination = order.destinationTexts.firstOrNull() ?: return base
        return "$base | Tujuan: ${shorten(destination, 48)}"
    }

    // ---------------------------------------------------------------------------------------------
    // Tombol terima & cakupan kartu order
    // ---------------------------------------------------------------------------------------------

    private fun findAcceptNode(textNodes: List<UiNode>): UiNode? {
        val withBounds = textNodes.filter { it.bounds != null }
        val boundaryMatches = withBounds.filter { acceptBoundaryRegex.containsMatchIn(it.text) }
        boundaryMatches.lastOrNull { isClickableish(it) }?.let { return it }
        boundaryMatches.lastOrNull()?.let { return it }
        // Cadangan perilaku v5: pencocokan substring biasa.
        return withBounds.lastOrNull { node -> acceptKeywords.any { node.lower.contains(it) } }
    }

    private fun isClickableish(node: UiNode): Boolean {
        var current: UiNode? = node
        var hops = 0
        while (current != null && hops < 3) {
            if (current.clickable) return true
            current = current.parent
            hops++
        }
        return false
    }

    /** Leluhur terkecil dari tombol terima yang memuat harga (Rp) DAN jarak (km/m). */
    private fun findOrderScope(acceptNode: UiNode): UiNode? {
        var current: UiNode? = acceptNode
        while (current != null) {
            if (current.subtreePrice && current.subtreeDistance) return current
            current = current.parent
        }
        return null
    }

    // ---------------------------------------------------------------------------------------------
    // Ekstraksi alamat tujuan (Orderan Searah)
    // ---------------------------------------------------------------------------------------------

    private fun extractDestinations(nodes: List<UiNode>): DestinationInfo {
        // 1) resource-id yang jelas menandai tujuan (mis. tv_drop_off_address)
        val byId = removeContainers(nodes.filter { isDestinationId(it.viewId) && isPlaceCandidate(it.text) })
        if (byId.isNotEmpty()) return DestinationInfo(distinctTexts(byId), "resource-id")

        // 2) Label teks: "Tujuan", "Antar ke", "Drop-off", "Penerima", ... (baris sendiri atau "Label: nilai")
        val byLabel = extractByLabel(nodes)
        if (byLabel.isNotEmpty()) return DestinationInfo(byLabel, "label")

        // 3) resource-id alamat generik: alamat pertama = jemput, sisanya = tujuan
        val addressIds = sortVisually(
            removeContainers(nodes.filter { isGenericAddressId(it.viewId) && isPlaceCandidate(it.text) })
        )
        if (addressIds.size >= 2) {
            return DestinationInfo(distinctTexts(addressIds.drop(1)), "urutan-id")
        }

        // 4) Urutan teks berbentuk alamat: alamat pertama = jemput, sisanya = tujuan (multi-stop)
        val candidates = sortVisually(removeContainers(nodes.filter { isAddressLike(it) }))
        if (candidates.size >= 2) {
            return DestinationInfo(distinctTexts(candidates.drop(1)), "urutan-alamat")
        }
        return DestinationInfo(
            emptyList(),
            if (candidates.size == 1) "hanya 1 alamat terbaca" else "tidak ada alamat terbaca"
        )
    }

    private fun extractByLabel(nodes: List<UiNode>): List<String> {
        val found = ArrayList<String>()
        var takeBudget = 0
        var skipBudget = 0
        for (node in nodes) {
            val label = normalizeLabel(node.lower)
            if (label in destinationLabels) {
                takeBudget = 2
                skipBudget = 2
                continue
            }
            if (label in pickupLabels) {
                takeBudget = 0
                continue
            }

            val inline = inlineLabelValue(node.text, node.lower)
            if (inline != null) {
                if (inline.isDestination && isPlaceCandidate(inline.value)) {
                    found.add(inline.value)
                }
                takeBudget = 0
                continue
            }

            if (takeBudget > 0) {
                if (isPlaceCandidate(node.text)) {
                    found.add(node.text)
                    takeBudget--
                } else if (skipBudget > 0) {
                    skipBudget--
                } else {
                    takeBudget = 0
                }
            }
        }
        return found.distinctBy { normalizeForMatch(it) }
    }

    private fun inlineLabelValue(text: String, lower: String): InlineLabel? {
        for (phrase in destinationPrefixPhrases) {
            if (lower.startsWith(phrase) && text.length > phrase.length) {
                return InlineLabel(text.substring(phrase.length).trim(), true)
            }
        }
        val separatorIndex = text.indexOf(':')
        if (separatorIndex <= 0 || separatorIndex >= text.length - 1) return null
        val head = normalizeLabel(lower.substring(0, separatorIndex))
        val value = text.substring(separatorIndex + 1).trim()
        if (value.isEmpty()) return null
        return when (head) {
            in destinationLabels -> InlineLabel(value, true)
            in pickupLabels -> InlineLabel(value, false)
            else -> null
        }
    }

    private fun isDestinationId(viewId: String): Boolean {
        if (viewId.isEmpty()) return false
        val tail = idTail(viewId)
        return destinationIdTokens.any { tail.contains(it) } && pickupIdTokens.none { tail.contains(it) }
    }

    private fun isGenericAddressId(viewId: String): Boolean {
        if (viewId.isEmpty()) return false
        val tail = idTail(viewId)
        return genericAddressIdTokens.any { tail.contains(it) }
    }

    private fun idTail(viewId: String): String =
        viewId.substringAfterLast('/').lowercase(Locale.ROOT)

    /** Longgar: teks yang mungkin nama tempat (bukan harga, jarak, waktu, atau tombol). */
    private fun isPlausiblePlace(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.length < 3 || trimmed.length > 240) return false
        if (letterCount(trimmed) < 3) return false
        if (rupiahRegex.containsMatchIn(trimmed)) return false
        if (isDistanceOnly(trimmed)) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        val hasAddressToken = addressTokenRegex.containsMatchIn(lower)
        if (!hasAddressToken && (clockRegex.containsMatchIn(lower) || timeWordRegex.containsMatchIn(lower))) return false
        if (!hasAddressToken && acceptBoundaryRegex.containsMatchIn(lower)) return false
        return true
    }

    /** Seperti [isPlausiblePlace], tetapi menolak teks yang seluruhnya kosakata UI (mis. "Motor", "Detail Pesanan"). */
    private fun isPlaceCandidate(text: String): Boolean {
        if (!isPlausiblePlace(text)) return false
        val lower = text.lowercase(Locale.ROOT)
        if (addressTokenRegex.containsMatchIn(lower)) return true
        val words = wordRegex.findAll(lower).map { it.value }.toList()
        return words.isNotEmpty() && !words.all { it in nonPlaceWords }
    }

    /** Ketat: teks yang berbentuk alamat (dipakai untuk strategi urutan). */
    private fun isAddressLike(node: UiNode): Boolean {
        val text = node.text.trim()
        if (text.length < 4 || !isPlausiblePlace(text)) return false
        val lower = node.lower
        if (addressTokenRegex.containsMatchIn(lower)) return true

        val words = wordRegex.findAll(lower).map { it.value }.toList()
        if (words.isEmpty() || words.any { it in nonPlaceWords }) return false
        if (text.contains(',') && words.size >= 2) return true
        if (words.size >= 2) return true
        val single = words[0]
        return single.length >= 4 && text.first().isUpperCase()
    }

    private fun isDistanceOnly(text: String): Boolean {
        if (!kmRegex.containsMatchIn(text) && !meterRegex.containsMatchIn(text)) return false
        val stripped = meterRegex.replace(kmRegex.replace(text, " "), " ")
        return letterCount(stripped) < 3
    }

    /** Buang node "pembungkus" yang teksnya menggabungkan node lain di dalamnya. */
    private fun removeContainers(list: List<UiNode>): List<UiNode> {
        if (list.size < 2) return list
        return list.filter { candidate ->
            list.none { other ->
                other !== candidate && other.order > candidate.order && other.order < candidate.endOrder
            }
        }
    }

    /** Urutkan dari atas ke bawah, kiri ke kanan (bila semua punya koordinat). */
    private fun sortVisually(list: List<UiNode>): List<UiNode> {
        if (list.size < 2 || list.any { it.bounds == null }) return list
        return list.sortedWith(
            compareBy<UiNode>({ it.bounds?.top ?: 0 }, { it.bounds?.left ?: 0 })
        )
    }

    private fun distinctTexts(list: List<UiNode>): List<String> =
        list.map { it.text.trim() }.distinctBy { normalizeForMatch(it) }

    // ---------------------------------------------------------------------------------------------
    // Snapshot builders
    // ---------------------------------------------------------------------------------------------

    private fun snapshotFromAccessibility(root: AccessibilityNodeInfo): Snapshot {
        val nodes = ArrayList<UiNode>(256)

        fun build(info: AccessibilityNodeInfo, parent: UiNode?, depth: Int): UiNode {
            val text = info.text?.toString()?.trim().orEmpty()
            val desc = info.contentDescription?.toString()?.trim().orEmpty()
            val rect = Rect()
            info.getBoundsInScreen(rect)
            val node = UiNode(
                text = joinTexts(text, desc),
                viewId = info.viewIdResourceName.orEmpty(),
                bounds = if (rect.isEmpty) null else rect,
                clickable = info.isClickable,
                parent = parent
            )
            nodes.add(node)
            if (depth < MAX_DEPTH) {
                for (i in 0 until info.childCount) {
                    if (nodes.size >= MAX_NODES) break
                    val child = try {
                        info.getChild(i)
                    } catch (_: Throwable) {
                        null
                    } ?: continue
                    build(child, node, depth + 1)
                }
            }
            return node
        }

        val rootNode = build(root, null, 0)
        return finalizeSnapshot(rootNode, nodes)
    }

    private fun snapshotFromXml(xmlContent: String): Snapshot? {
        if (xmlContent.isBlank() || !xmlContent.contains("<node")) return null

        val root = UiNode("", "", null, false, null)
        val nodes = ArrayList<UiNode>(256)
        nodes.add(root)
        // null di stack = node yang diabaikan (paket lain) beserta seluruh turunannya.
        val stack = ArrayList<UiNode?>()

        try {
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setInput(StringReader(xmlContent))
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG && parser.name == "node") {
                    val parent: UiNode? = if (stack.isEmpty()) root else stack[stack.size - 1]
                    val pkg = parser.getAttributeValue(null, "package").orEmpty()
                    if (parent == null || (pkg.isNotEmpty() && pkg != LalamoveLauncher.PACKAGE) || nodes.size >= MAX_NODES) {
                        stack.add(null)
                    } else {
                        val text = parser.getAttributeValue(null, "text").orEmpty().trim()
                        val desc = parser.getAttributeValue(null, "content-desc").orEmpty().trim()
                        val node = UiNode(
                            text = joinTexts(text, desc),
                            viewId = parser.getAttributeValue(null, "resource-id").orEmpty(),
                            bounds = parseBounds(parser.getAttributeValue(null, "bounds").orEmpty()),
                            clickable = parser.getAttributeValue(null, "clickable") == "true",
                            parent = parent
                        )
                        nodes.add(node)
                        stack.add(node)
                    }
                } else if (eventType == XmlPullParser.END_TAG && parser.name == "node") {
                    if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
                }
                eventType = parser.next()
            }
        } catch (_: Throwable) {
            // XML terpotong: tetap pakai node yang sudah terbaca.
        }

        if (nodes.size <= 1) return null
        return finalizeSnapshot(root, nodes)
    }

    /** Hitung urutan preorder, rentang subtree, dan penanda harga/jarak per subtree (O(n)). */
    private fun finalizeSnapshot(root: UiNode, nodes: List<UiNode>): Snapshot {
        for ((index, node) in nodes.withIndex()) {
            node.order = index
            node.endOrder = index + 1
            if (node.text.isNotEmpty()) {
                node.hasPrice = rupiahRegex.containsMatchIn(node.text)
                node.hasDistance = kmRegex.containsMatchIn(node.text) || hasMeterDistance(node.text)
            }
            node.subtreePrice = node.hasPrice
            node.subtreeDistance = node.hasDistance
        }
        for (index in nodes.indices.reversed()) {
            val node = nodes[index]
            val parent = node.parent ?: continue
            if (node.endOrder > parent.endOrder) parent.endOrder = node.endOrder
            if (node.subtreePrice) parent.subtreePrice = true
            if (node.subtreeDistance) parent.subtreeDistance = true
        }
        return Snapshot(root, nodes)
    }

    // ---------------------------------------------------------------------------------------------
    // Utilitas teks
    // ---------------------------------------------------------------------------------------------

    private fun hasMeterDistance(text: String): Boolean {
        return meterRegex.findAll(text).any { match ->
            val meters = match.groupValues[1].toFloatOrNull()
            meters != null && meters in 50f..999f
        }
    }

    private fun joinTexts(text: String, desc: String): String = when {
        text.isEmpty() -> desc
        desc.isEmpty() || desc == text -> text
        else -> "$text $desc"
    }

    private fun normalizeLabel(lower: String): String =
        lower.trim().trimEnd(':', '-', ' ').replace(whitespaceRegex, " ")

    private fun normalizeForMatch(text: String): String =
        nonAlphaNumRegex.replace(text.lowercase(Locale.ROOT), " ").trim().replace(whitespaceRegex, " ")

    private fun letterCount(text: String): Int = letterRegex.findAll(text).count()

    private fun shorten(text: String, max: Int): String =
        if (text.length <= max) text else text.take(max - 1).trimEnd() + "…"

    private fun formatKm(value: Float): String = String.format(Locale.US, "%.1f", value)

    private fun parseBounds(boundsStr: String): Rect? {
        val match = boundsRegex.find(boundsStr) ?: return null
        val left = match.groupValues[1].toIntOrNull() ?: return null
        val top = match.groupValues[2].toIntOrNull() ?: return null
        val right = match.groupValues[3].toIntOrNull() ?: return null
        val bottom = match.groupValues[4].toIntOrNull() ?: return null
        if (right <= left || bottom <= top) return null
        return Rect(left, top, right, bottom)
    }
}
