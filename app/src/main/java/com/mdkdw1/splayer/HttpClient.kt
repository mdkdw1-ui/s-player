package com.mdkdw1.splayer

import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.InetAddress

/**
 * OkHttp 클라이언트 공용 팩토리.
 * - Android 기기에서 IPv6 우선 DNS 응답으로 연결이 지연/실패하는 문제를 피하기 위해 IPv4 주소를 우선 사용한다.
 * - 일회성 클라이언트(fresh client)는 요청 직후 [releaseClient]로 커넥션 풀과 스레드를 정리해 누수를 막는다.
 */
object HttpClient {

    val ipv4FirstDns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addrs = InetAddress.getAllByName(hostname)
            val ipv4 = addrs.filterIsInstance<Inet4Address>()
            return if (ipv4.isNotEmpty()) ipv4 else addrs.toList()
        }
    }

    fun newBuilder(): OkHttpClient.Builder =
        OkHttpClient.Builder()
            .dns(ipv4FirstDns)
            .retryOnConnectionFailure(true)

    /** 커넥션 풀/디스패처 스레드를 즉시 정리한다. 응답 본문을 모두 소비한 뒤에 호출할 것. */
    fun releaseClient(client: OkHttpClient) {
        try { client.connectionPool.evictAll() } catch (_: Exception) {}
        try { client.dispatcher.executorService.shutdown() } catch (_: Exception) {}
        try { client.cache?.close() } catch (_: Exception) {}
    }
}
