package jcinterpret.signature

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class SignatureParserTest {

    @ParameterizedTest
    @ValueSource(strings = ["Z", "B", "C", "S", "I", "J", "F", "D", "V", "Ljava/lang/Object;", "[I", "[[Ljava/lang/String;", "LA\$B;"])
    fun `types round trip`(text: String) =
        assertEquals(text, SignatureParser(text).parseTypeSignature().toString())

    @ParameterizedTest
    @ValueSource(strings = ["LA;<init>()V", "LA;m(I[JLjava/lang/String;)[[D", "LA;m()LB;"])
    fun `methods round trip`(text: String) =
        assertEquals(text, SignatureParser(text).parseQualifiedMethodSignature().toString())

    @Test
    fun `equal signatures have equal hashes`() {
        val one = SignatureParser("LA;m(I[J)V").parseQualifiedMethodSignature()
        val two = SignatureParser("LA;m(I[J)V").parseQualifiedMethodSignature()
        assertEquals(one, two)
        assertEquals(one.hashCode(), two.hashCode())
    }

    @Test
    fun `boxing adds dimensions`() =
        assertEquals("[[I", PrimitiveTypeSignature.INT.boxToArray(2).toString())

    @Test
    fun `malformed types are rejected`() {
        assertThrows(IllegalStateException::class.java) { SignatureParser("Q").parseTypeSignature() }
        assertThrows(IllegalArgumentException::class.java) { ClassTypeSignature("LA;") }
    }
}
