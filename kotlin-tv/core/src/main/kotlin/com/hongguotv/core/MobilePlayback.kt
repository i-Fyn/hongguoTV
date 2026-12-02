// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Signing returns the final URL because v5 selects its digest branch through the request ticket. */
internal data class MobileSignedRequest(val url: String, val headers: Map<String, String>)

internal fun interface MobilePlaybackSigner {
    fun sign(url: String, body: ByteArray, device: Map<String, String>): MobileSignedRequest
    val currentAppProtocol: Boolean get() = false
}

internal object MobilePlayback {
    private const val PRIMARY_MODEL_HOST = "api5-normal-sinfonlinea.fqnovel.com"
    private val v5Signer = Signer(mobileV5 = true)
    val signer = object : MobilePlaybackSigner {
        override val currentAppProtocol = true
        override fun sign(url: String, body: ByteArray, device: Map<String, String>): MobileSignedRequest {
            val parsed = url.toHttpUrl()
            val values = parsed.queryParameterNames.associateWith { parsed.queryParameter(it)!! }
            val now = values.getValue("_rticket").toLong()
            val request = v5Signer.signPlayback(parsed.newBuilder().query(null).build().toString(), values, body, now)
            return MobileSignedRequest(request.url, request.headers)
        }
    }

    private fun query(device: Map<String, String>, currentApp: Boolean = false): Map<String, String> =
        (if (currentApp) linkedMapOf(
            "ac" to "wifi", "aid" to "8662", "app_name" to "novelread",
            "channel" to "vivo_8662_64", "compliance_status" to "0",
            "device_platform" to "android", "device_type" to "PGT-AN10", "device_brand" to "HONOR",
            "dragon_device_type" to "phone", "dpi" to "280", "host_abi" to "arm64-v8a",
            "is_android_pad_screen" to "0", "language" to "zh",
            "manifest_version_code" to "74332", "need_personal_recommend" to "1",
            "os" to "android", "os_api" to "31", "os_version" to "12",
            "player_so_load" to "1", "pv_player" to "74332",
            "resolution" to "1920*1080", "rom_version" to "V417IR+release-keys",
            "ssmix" to "a", "update_version_code" to "74332",
            "version_code" to "74332", "version_name" to "7.4.3.32",
            "iid" to device.getValue("iid"), "cdid" to device.getValue("cdid"),
            "device_id" to device.getValue("device_id")) else
        linkedMapOf("aid" to "8662", "app_name" to "novelread",
            "version_code" to "74332", "version_name" to "7.4.3.32",
            "channel" to "vivo_8662_64", "device_platform" to "android",
            "device_type" to "PGT-AN10", "os_version" to "12", "update_version_code" to "74332",
            "iid" to device.getValue("iid"), "cdid" to device.getValue("cdid"),
            "device_id" to device.getValue("device_id"))) +
            (device["klink_egdi"]?.takeIf { it.isNotBlank() }?.let { mapOf("klink_egdi" to it) }
                ?: emptyMap())

    /** video_tab 的独立画像：官方目录/播放回退用 7.3.9.32 + 25053RT47C，不能沿用 v5 的 74332 画像。 */
    private fun videoTabQuery(device: Map<String, String>): Map<String, String> =
        linkedMapOf(
            "ac" to "wifi", "aid" to "8662", "app_name" to "novelread",
            "channel" to "update_64", "compliance_status" to "0",
            "device_brand" to "Redmi", "device_platform" to "android", "device_type" to "25053RT47C",
            "dpi" to "520", "dragon_device_type" to "phone", "host_abi" to "arm64-v8a",
            "is_android_pad_screen" to "0", "language" to "zh",
            "manifest_version_code" to "73932", "need_personal_recommend" to "1",
            "os" to "android", "os_api" to "36", "os_version" to "16",
            "player_so_load" to "1", "pv_player" to "73932",
            "resolution" to "1280*2772", "rom_version" to "V417IR+release-keys",
            "ssmix" to "a", "update_version_code" to "73932",
            "version_code" to "73932", "version_name" to "7.3.9.32",
            "iid" to device.getValue("iid"), "device_id" to device.getValue("device_id"),
        ) + (device["cdid"]?.takeIf { it.isNotBlank() }?.let { mapOf("cdid" to it) } ?: emptyMap()) +
            (device["klink_egdi"]?.takeIf { it.isNotBlank() }?.let { mapOf("klink_egdi" to it) } ?: emptyMap())

    /** The player GET also requires v5, including MD5(empty) rather than a zero body digest.
     * Wire profile verified against hongguo-drama 92df757 and hongguo-tv 9e7386f.
     */
    fun videoTabRequest(id: String, device: Map<String, String>, host: String, now: Long,
                        cookie: String = "", signing: MobilePlaybackSigner = signer): Request.Builder {
        require(id.matches(Regex("[0-9]{1,30}")))
        RequestScope.ensureActive()
        val values = videoTabQuery(device) + linkedMapOf(
            "video_id" to id, "video_id_type" to "0", "device_level" to "1",
            "need_all_video_definition" to "1", "need_mp4_align" to "0", "use_os_player" to "0",
            "video_platform" to "1024", "source" to "0", "from_video_id" to "", "_rticket" to now.toString(),
        )
        val url = "https://$host/reading/bookapi/video_tab/multi_video_model/v1/"
            .toHttpUrl().newBuilder().apply { values.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val signed = signing.sign(url.toString(), ByteArray(0), device)
        RequestScope.ensureActive()
        return Request.Builder().url(signed.url).get()
            .header("User-Agent", VendorConstants.VIDEO_UA)
            .header("Accept", "application/json; charset=utf-8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .apply { if (cookie.isNotBlank()) header("Cookie", cookie) }
            .apply {
                signed.headers.forEach { (k, v) -> header(k, v) }
                // Empty bytes are signing input only: the GET has no body or POST headers.
                removeHeader("x-ss-stub")
                removeHeader("Content-Type")
                removeHeader("Content-Encoding")
            }
    }

    /** Last-resort tab GET without signatures, matching the official APK's anonymous read path.
     * Some episodes return 200/0B for every signed form while this identity-scoped GET still
     * returns the model, so it is only tried after a signed-empty response.
     */
    fun unsignedVideoTabRequest(id: String, device: Map<String, String>, host: String, now: Long,
                                cookie: String): Request.Builder {
        require(id.matches(Regex("[0-9]{1,30}")))
        RequestScope.ensureActive()
        val values = videoTabQuery(device) + linkedMapOf(
            "video_id" to id, "video_id_type" to "0", "device_level" to "1",
            "need_all_video_definition" to "1", "need_mp4_align" to "0", "use_os_player" to "0",
            "video_platform" to "1024", "source" to "0", "from_video_id" to "",
            "_rticket" to now.toString(),
        )
        val url = "https://$host/reading/bookapi/video_tab/multi_video_model/v1/"
            .toHttpUrl().newBuilder().apply { values.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        return Request.Builder().url(url).get()
            .header("User-Agent", "com.phoenix.read/71532 (Linux; U; Android 9; SM-N9860; Build/PQ3A.190705.10241111;tt-ok/3.12.13.20)")
            .header("Accept", "application/json; charset=utf-8,application/x-protobuf")
            .header("Sdk-Version", "2")
            .header("X-XS-From-Web", "0")
            .apply { if (cookie.isNotBlank()) header("Cookie", cookie) }
    }

    /** 2026-12 官方单集播放模型（`video_model/v1`），当前主路径。 */
    fun singleLadder(
        id: String,
        device: Map<String, String>,
        http: OkHttpClient,
        now: Long,
        trace: PlaybackRequestTrace = PlaybackRequestTrace(),
    ): StreamLadder {
        require(id.matches(Regex("[0-9]{1,30}")))
        RequestScope.ensureActive()
        val payload =
            """{"biz_param":{"detail_page_version":0,"device_level":1,"need_all_video_definition":true,"need_mp4_align":false,"use_os_player":false,"use_server_dns":false,"video_platform":3},"video_id":"$id"}"""
                .toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(payload) }
        val bytes = output.toByteArray()
        val signed =
            v5Signer.signSingleV5(
                "https://$PRIMARY_MODEL_HOST/novel/player/video_model/v1/",
                query(device, currentApp = true),
                bytes,
                now,
            )
        RequestScope.ensureActive()
        val request =
            Request.Builder()
                .url(signed.url)
                .apply { signed.headers.forEach { (k, v) -> header(k, v) } }
                .post(bytes.toRequestBody("application/json; charset=utf-8".toMediaType()))
        val transport = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
        return RequestScope.execute(transport.newCall(request.build())) { response ->
            if (!response.isSuccessful) {
                trace.response(PlaybackRequestTrace.Stage.SINGLE, PRIMARY_MODEL_HOST, response.code, null, response.protocol)
                throw PlaybackSourceException(PlaybackSourceException.Reason.HTTP_REJECTED, response.code)
            }
            val body = response.body ?: throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
            val limit = 2 * 1024 * 1024L
            val source = body.source()
            source.request(limit + 1)
            val bytesRead = source.buffer.size
            if (bytesRead > limit) throw IOException("播放信息过大")
            val text = source.readUtf8()
            trace.response(PlaybackRequestTrace.Stage.SINGLE, PRIMARY_MODEL_HOST, response.code, bytesRead.toInt(), response.protocol)
            if (text.isBlank()) {
                trace.note("empty")
                if (!response.header("Retry-After").isNullOrBlank()) {
                    trace.note("backoff")
                    throw PlaybackServiceBackoffException()
                }
                throw EmptyPlaybackResponseException("stage=single-v5").apply {
                    addSuppressed(PlaybackDiagnosticException("single-v5=${response.code}/${bytesRead}B"))
                }
            }
            val root =
                try {
                    JSONObject(text)
                } catch (_: Exception) {
                    trace.note("invalid")
                    throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
                }
            try {
                PlaybackModels.checkStatus(root)
            } catch (rejected: PlaybackSourceException) {
                trace.note("c${rejected.upstreamCode ?: "?"}")
                throw rejected
            }
            val data = root.optJSONObject("data")
                ?: throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
            val model =
                when {
                    data.has("video_model") ->
                        PlaybackModels.objectValue(data.opt("video_model"))
                            ?: throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
                    data.has("video_list") -> data
                    else -> throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
                }
            val rows = PlaybackModels.renditions(model)
            if (rows.isEmpty()) {
                trace.note("compat")
                return@execute compatibleLadder(model, transport, trace)
            }
            StreamLadder(rows)
        }
    }

    fun ladder(
        id: String,
        device: Map<String, String>,
        http: OkHttpClient,
        signer: MobilePlaybackSigner,
        now: Long,
        host: String? = null,
        trace: PlaybackRequestTrace = PlaybackRequestTrace(),
    ): StreamLadder {
        require(id.matches(Regex("[0-9]{1,30}")))
        RequestScope.ensureActive()
        val currentApp = signer.currentAppProtocol
        val query = query(device, currentApp) + ("_rticket" to now.toString())
        val origin = host ?: if (currentApp) PRIMARY_MODEL_HOST else PRIMARY_MODEL_HOST
        val endpoint = "https://$origin/novel/player/multi_video_model/player/v1"
        val url = endpoint
            .toHttpUrl().newBuilder().apply { query.forEach { (k,v) -> addQueryParameter(k,v) } }.build()
        // TV uses platform decoders, not the official app's bytevc2 decoder.
        // Level 1 negotiates compatible renditions (bytevc1/h264) for the same episode.
        val payload = JSONObject("""{"biz_param":{"detail_page_version":0,"device_level":1,"disable_digg_stat":false,"disable_video_relate_book":false,"need_all_video_definition":true,"need_mp4_align":false,"use_os_player":false,"use_server_dns":false,"video_platform":1024},"mixed_video_id_map":{"1004":["$id"]},"dr_scene":"player"}""")
        val raw = payload.toString().toByteArray(Charsets.UTF_8)
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(raw) }
        val bytes = output.toByteArray()
        val request = Request.Builder().url(url)
            .header("User-Agent", if (currentApp)
                "com.phoenix.read/73932 (Linux; U; Android 12; zh_CN_#Hans; PGT-AN10; Build/V417IR;tt-ok/3.12.13.20)" else
                "com.phoenix.read/73932 (Linux; U; Android 12; zh_CN_#Hans; PGT-AN10; Build/V417IR;tt-ok/3.12.13.20)")
            .header("Accept", "application/json").header("Content-Encoding", "gzip")
            .header("x-ss-stub", MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02X".format(it) })
        val signed = signer.sign(url.toString(), bytes, device)
        request.url(signed.url)
        signed.headers.forEach { (k,v) -> request.header(k,v) }
        RequestScope.ensureActive()
        request.post(bytes.toRequestBody("application/json; charset=utf-8".toMediaType()))
        val transport = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
        return RequestScope.execute(transport.newCall(request.build())) { response ->
            if (!response.isSuccessful) {
                trace.response(PlaybackRequestTrace.Stage.POST, origin, response.code, null, response.protocol)
                throw PlaybackSourceException(PlaybackSourceException.Reason.HTTP_REJECTED, response.code)
            }
            val body = response.body ?: throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
            val limit = 2 * 1024 * 1024L
            if (body.contentLength() > limit) throw IOException("播放信息过大")
            val source = body.source()
            source.request(limit + 1)
            val bytesRead = source.buffer.size
            if (bytesRead > limit) throw IOException("播放信息过大")
            val text = source.readUtf8()
            trace.response(PlaybackRequestTrace.Stage.POST, origin, response.code, bytesRead.toInt(), response.protocol)
            if (text.isBlank()) {
                trace.note("empty")
                if (!response.header("Retry-After").isNullOrBlank()) {
                    trace.note("backoff")
                    throw PlaybackServiceBackoffException()
                }
                throw EmptyPlaybackResponseException("stage=mobile-model").apply {
                    addSuppressed(PlaybackDiagnosticException("mobile-model=${response.code}/${bytesRead}B"))
                }
            }
            val root = try { JSONObject(text) } catch (_: Exception) {
                trace.note("invalid")
                throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
            }
            try {
                PlaybackModels.checkStatus(root)
            } catch (rejected: PlaybackSourceException) {
                trace.note("c${rejected.upstreamCode ?: "?"}")
                throw rejected
            }
            val data = root.optJSONObject("data")
                ?: throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
            val entries = data.optJSONObject("1004") ?: data
            val model = PlaybackModels.objectValue(entries.optJSONObject(id)?.opt("video_model"))
                ?: throw PlaybackSourceException(PlaybackSourceException.Reason.NO_PLAYABLE_SOURCE)
            val rows = PlaybackModels.renditions(model)
            if (rows.isEmpty() && currentApp) {
                trace.note("compat")
                return@execute compatibleLadder(model, transport, trace)
            }
            if (rows.isEmpty()) throw PlaybackSourceException(PlaybackSourceException.Reason.NO_PLAYABLE_SOURCE)
            StreamLadder(rows)
        }
    }

    /** App-provided VOD codec negotiation; no website or account headers.
     * 与官方 App 一致：先取原备用模型（保留 key_seed），再按 codec 协商；每步都合并模型。
     */
    private fun compatibleLadder(
        model: JSONObject,
        transport: OkHttpClient,
        trace: PlaybackRequestTrace = PlaybackRequestTrace(),
    ): StreamLadder {
        val endpoint = PlaybackModels.fallback(model)
            ?: throw PlaybackSourceException(PlaybackSourceException.Reason.NO_PLAYABLE_SOURCE)
        var current: JSONObject? = null
        fun fetch(params: List<Pair<String, String>>, stage: PlaybackRequestTrace.Stage): JSONObject {
            RequestScope.ensureActive()
            val url =
                endpoint.toHttpUrl().newBuilder().apply {
                    params.forEach { (k, v) -> setQueryParameter(k, v) }
                }.build()
            val request = Request.Builder().url(url)
                .header("User-Agent", VendorConstants.VIDEO_UA)
                .header("Accept", "application/json").get().build()
            return RequestScope.execute(transport.newCall(request)) { response ->
                if (!response.isSuccessful) {
                    trace.response(stage, url.host, response.code, null, response.protocol)
                    throw PlaybackSourceException(PlaybackSourceException.Reason.HTTP_REJECTED, response.code)
                }
                val source = response.body?.source()
                    ?: throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
                source.request(2 * 1024 * 1024L + 1)
                val bytesRead = source.buffer.size
                if (bytesRead > 2 * 1024 * 1024L) throw IOException("播放信息过大")
                trace.response(stage, url.host, response.code, bytesRead.toInt(), response.protocol)
                val root = try { JSONObject(source.readUtf8()) } catch (_: Exception) {
                    trace.note("invalid")
                    throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
                }
                try {
                    PlaybackModels.checkStatus(root)
                } catch (rejected: PlaybackSourceException) {
                    trace.note("c${rejected.upstreamCode ?: "?"}")
                    throw rejected
                }
                root.optJSONObject("video_info")?.optJSONObject("data")
                    ?: root.optJSONObject("data")
                    ?: throw PlaybackSourceException(PlaybackSourceException.Reason.INVALID_RESPONSE)
            }
        }
        fun merged(base: JSONObject?, extra: JSONObject) =
            JSONObject(base?.toString() ?: "{}").apply {
                extra.keys().forEach { put(it, extra.get(it)) }
            }
        current = fetch(emptyList(), PlaybackRequestTrace.Stage.COMPAT_SHORT)
        renditions(merged(model, current)).takeIf { it.isNotEmpty() }?.let { return StreamLadder(it) }
        for (params in listOf(listOf("codec_type" to "1"), listOf("codec_type" to "0", "force_codec" to "h264"))) {
            val other = fetch(params, PlaybackRequestTrace.Stage.COMPAT_MULTI)
            val candidate = merged(current, other)
            renditions(candidate).takeIf { it.isNotEmpty() }?.let { return StreamLadder(it) }
            current = candidate
        }
        trace.note("no-source")
        throw PlaybackSourceException(PlaybackSourceException.Reason.NO_PLAYABLE_SOURCE)
    }

    private fun renditions(model: JSONObject): List<Rendition> = PlaybackModels.renditions(model)
}
