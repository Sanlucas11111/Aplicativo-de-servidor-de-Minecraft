package com.minehost.bedrock.core.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class AddonManifestParserTest {

    @Test
    fun parsesBedrockManifestWithDependencies() {
        val raw = """
            {
              "format_version": 2,
              "header": {
                "name": "Textura Otimizada Amigos",
                "description": "Textura leve para LG K40S",
                "uuid": "11111111-2222-3333-4444-555555555555",
                "version": [1, 2, 0]
              },
              "modules": [
                {
                  "type": "resources",
                  "uuid": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                  "version": [1, 2, 0]
                }
              ],
              "dependencies": [
                {
                  "uuid": "99999999-8888-7777-6666-555555555555",
                  "version": [1, 0, 0]
                }
              ]
            }
        """.trimIndent()

        val parsed = AddonManifestParser.parseManifest(raw, "textura_amigos", enabled = true, sizeBytes = 4096L)
        assertNotNull(parsed)
        assertEquals("Textura Otimizada Amigos", parsed!!.name)
        assertEquals("1.2.0", parsed.version)
        assertEquals("resources", parsed.type)
        assertEquals(listOf("99999999-8888-7777-6666-555555555555"), parsed.dependencies)
    }
}
