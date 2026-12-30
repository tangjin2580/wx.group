package io.github.wxgroup.reborn.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分身通用适配的核心纯逻辑：宿主包识别、作用域编解码、uid→用户 id 换算。
 * 这些规则一旦出错，主微信与分身就会互相串数据或被入口误拦。
 */
class HostPackagesTest {

    @Test
    fun `微信家族包名识别覆盖主包与常见分身命名`() {
        assertTrue(HostPackages.isWeChatFamily("com.tencent.mm"))
        assertTrue(HostPackages.isWeChatFamily("com.tencent.mm.clone"))
        assertTrue(HostPackages.isWeChatFamily("com.tencent.mm_dual"))
        assertTrue(HostPackages.isWeChatFamily("com.wechat.dual"))
        assertTrue(HostPackages.isWeChatFamily("com.example.weixin2"))
        assertFalse(HostPackages.isWeChatFamily("io.github.wxgroup"))
        assertFalse(HostPackages.isWeChatFamily("com.example.app"))
    }

    @Test
    fun `主用户官方包沿用 legacy 作用域以保证旧数据继承`() {
        assertEquals(
            "com.tencent.mm",
            HostPackages.Target("com.tencent.mm", 0).scope
        )
        assertEquals(
            "com.tencent.mm.clone",
            HostPackages.Target("com.tencent.mm.clone", 0).scope
        )
    }

    @Test
    fun `多用户分身与改包名分身各自独立作用域`() {
        assertEquals(
            "u10_com.tencent.mm",
            HostPackages.Target("com.tencent.mm", 10).scope
        )
        assertEquals(
            "u10_com.tencent.mm.clone",
            HostPackages.Target("com.tencent.mm.clone", 10).scope
        )
    }

    @Test
    fun `作用域可还原且非法输入被拒绝`() {
        val t = HostPackages.Target("com.tencent.mm", 10)
        assertEquals(t, HostPackages.targetOfScope(t.scope))
        assertEquals(
            HostPackages.Target("com.tencent.mm", 0),
            HostPackages.targetOfScope("com.tencent.mm")
        )
        assertNull(HostPackages.targetOfScope("bad scope!"))
        assertNull(HostPackages.targetOfScope(null))
    }

    @Test
    fun `uid 换算用户 id 与 UserHandle getUserId 等价`() {
        assertEquals(0, HostPackages.userIdOfUid(10_000))
        assertEquals(0, HostPackages.userIdOfUid(10_123))
        assertEquals(10, HostPackages.userIdOfUid(1_010_000))
        assertEquals(999, HostPackages.userIdOfUid(99_900_123))
    }
}
