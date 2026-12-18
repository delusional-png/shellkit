package dev.shellkit.app

import dev.shellkit.app.engine.ShaderExtractor
import org.junit.Assert.assertTrue
import org.junit.Test

class PythonRunnerContractTest {

    @Test
    fun fallbackShaderIndexHasHeader() {
        val empty = ShaderExtractor.emptyIndex("tiger")
        assertTrue(empty.indexTsv.startsWith("path\tsize\tengine\n"))
    }
}
