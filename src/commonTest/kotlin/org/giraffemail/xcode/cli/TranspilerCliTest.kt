package org.giraffemail.xcode.cli

import org.giraffemail.xcode.ast.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TranspilerCliTest {

    @Test
    fun `test CLI instantiation`() {
        val cli = TranspilerCli()
        assertNotNull(cli)
    }
    
    @Test
    fun `test CLI runs without throwing exceptions for help`() {
        val cli = TranspilerCli()
        
        // Test that help flag doesn't throw exceptions
        try {
            cli.run(arrayOf("--help"))
            // If we get here, no exception was thrown
            assertTrue(true)
        } catch (e: Exception) {
            // Should not throw exceptions for help
            assertTrue(false, "Help command should not throw exceptions: ${e.message}")
        }
    }
    
    @Test
    fun `test CLI runs without throwing exceptions for empty args`() {
        val cli = TranspilerCli()
        
        // Test that empty args don't throw exceptions
        try {
            cli.run(emptyArray())
            // If we get here, no exception was thrown
            assertTrue(true)
        } catch (e: Exception) {
            // Should not throw exceptions for empty args
            assertTrue(false, "Empty args should not throw exceptions: ${e.message}")
        }
    }
    
    @Test
    fun `test CLI handles invalid arguments gracefully`() {
        val cli = TranspilerCli()
        
        // Test various invalid argument combinations don't throw exceptions
        val testCases = arrayOf(
            arrayOf("-t", "unsupported", "test.py"),
            arrayOf("-s", "python", "-t", "python", "test.py"),
            arrayOf("nonexistent.py"),
            arrayOf("-t", "javascript") // missing input file
        )
        
        for (testCase in testCases) {
            try {
                cli.run(testCase)
                // If we get here, no exception was thrown (which is good)
                assertTrue(true)
            } catch (e: Exception) {
                // Should handle errors gracefully without throwing exceptions
                assertTrue(false, "CLI should handle errors gracefully: ${e.message}")
            }
        }
    }

    @Test
    fun `test CLI transpiles proof to lean and back without truncating UTF-8`() {
        val cli = TranspilerCli()
        val proofInputPath = "build/cli_test_OneOverNLimZero.proof"
        val leanOutputPath = "build/cli_test_OneOverNLimZero.lean"
        val recoveredProofPath = "build/cli_test_recovered.proof"

        val proofSource = """
            proof OneOverNLimZero(
                a: (Nat) => Real,
                ha: Proof[forall (n: Nat) { a(n) == 1 / Real(n) }]
            ): Proof[SeqLim(a, 0)] {
                goal.rewrite(SeqLim)
                take eps: Real
                take epsPos: Proof[eps > 0]
                take N = ceil(1 / eps) + 1
                take n: Nat
                take hn: Proof[n >= N]
                goal.rewrite(ha)
                goal.fieldSimplify()
                let bound: Proof[1 / eps < Real(N)] = ceilBound(1 / eps)
                let scaled: Proof[eps * Real(n) >= eps * Real(N)] = mulMono(cast(hn), epsPos.le)
                solve by arithmetic [scaled, bound]
            }
        """.trimIndent()

        val expectedLean = """
            theorem OneOverNLimZero
                (a : ℕ → ℝ)
                (ha : ∀ n : ℕ, a n = 1 / (↑n : ℝ)) :
                SeqLim a 0 := by
              rewrite [SeqLim]
              intro (eps : ℝ)
              intro (epsPos : eps > 0)
              let N := ⌈1 / eps⌉₊ + 1
              use ⌈1 / eps⌉₊ + 1
              intro (n : ℕ)
              intro (hn : n ≥ N)
              rewrite [ha]
              field_simp
              have bound : 1 / eps < (↑N : ℝ) := Nat.le_ceil (1 / eps)
              have scaled : eps * (↑n : ℝ) ≥ eps * (↑N : ℝ) := mul_le_mul_of_nonneg_left (by exact_mod_cast hn) epsPos.le
              linarith [scaled, bound]
        """.trimIndent()

        FileOperations.writeFileContent(proofInputPath, proofSource)
        cli.run(arrayOf("-t", "lean", "-o", leanOutputPath, proofInputPath))
        assertEquals(expectedLean, FileOperations.readFileContent(leanOutputPath))

        cli.run(arrayOf("-t", "proof", "-o", recoveredProofPath, leanOutputPath))
        assertEquals(proofSource, FileOperations.readFileContent(recoveredProofPath))
    }

    @Test
    fun `test CLI transpiles python to target javascript language`() {
        val cli = TranspilerCli()
        val pyInputPath = "build/cli_test_sample.py"
        val jsOutputPath = "build/cli_test_sample.js"

        FileOperations.writeFileContent(pyInputPath, "print('hello')\n")
        cli.run(arrayOf("-t", "javascript", "-o", jsOutputPath, pyInputPath))

        val jsOutput = FileOperations.readFileContent(jsOutputPath)
        assertTrue(jsOutput.contains("console.log"), "Expected JavaScript output, got: $jsOutput")
    }
}