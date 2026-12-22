package com.kaitaz.app.engine

import android.content.Context
import com.kaitaz.app.domain.CalculatorEngine

/**
 * PythonSandbox Hybrid v2 untuk KAI Taz:
 * 1. Jika aplikasi terpisah `com.kaitaz.pyengine` (Chaquopy CPython penuh) terpasang -> eksekusi via AIDL.
 * 2. Jika tidak terpasang / gagal bind -> otomatis fallback ke kalkulator BigDecimal & transpilasi ringan JsSandbox.
 */
class PythonSandbox(private val ctx: Context, private val jsSandbox: JsSandbox) {

    val engineClient = PythonEngineClient(ctx)

    suspend fun run(code: String, attachments: Map<String, String>, maxOutput: Int = 16_000): PyEngineExecResult {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return PyEngineExecResult("Error: kode Python kosong", true, 0L)

        // Prioritas 1: KAI Python Engine (CPython penuh via AIDL)
        if (engineClient.isInstalled()) {
            val res = engineClient.runPython(trimmed, attachments, timeoutMs = 30_000L, maxOutput = maxOutput)
            if (!res.engineUnavailable) return res
        }

        // Fallback 1: Ekspresi aritmetika 1 baris -> BigDecimal (< 5 ms)
        if (!trimmed.contains('\n') && !trimmed.contains('=') && !trimmed.contains("print(") && !trimmed.contains("for ")) {
            val calc = CalculatorEngine.evaluate(trimmed.replace("**", "^"))
            if (!calc.error) return PyEngineExecResult(calc.value, false, calc.ms)
        }

        // Fallback 2: Transpilasi ringan ke JsSandbox
        return try {
            val r = jsSandbox.run(transpile(trimmed), attachments, 15_000, maxOutput)
            PyEngineExecResult(r.output, r.error, r.ms)
        } catch (e: Exception) {
            PyEngineExecResult("Error Python fallback: ${e.message}", true, 0L)
        }
    }

    private fun transpile(py: String): String {
        val pre = "const True=true,False=false,None=null;const print=(...a)=>console.log(...a);const len=x=>(x&&x.length!==undefined)?x.length:Object.keys(x||{}).length;const sum=a=>a.reduce((x,y)=>x+y,0);const abs=Math.abs,round=(x,n=0)=>Number(x.toFixed(n));const range=(a,b,s=1)=>{const r=[];const st=b===undefined?0:a,en=b===undefined?a:b;for(let i=st;s>0?i<en:i>en;i+=s)r.push(i);return r;};const math={sqrt:Math.sqrt,pow:Math.pow,pi:Math.PI,e:Math.E,sin:Math.sin,cos:Math.cos,tan:Math.tan,log:Math.log,log10:Math.log10,floor:Math.floor,ceil:Math.ceil};const statistics={mean:a=>sum(a)/a.length};\n"
        val out = StringBuilder(pre)
        val indents = ArrayDeque<Int>().apply { add(0) }
        val fD = Regex("f\"([^\"]*)\"")
        val fS = Regex("f'([^']*)'")
        for (raw in py.lines()) {
            val st = raw.trim()
            if (st.isEmpty() || st.startsWith("#") || st.startsWith("import ") || st.startsWith("from ")) continue
            val ind = raw.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            while (indents.size > 1 && ind < indents.last()) { indents.removeLast(); out.append("}\n") }
            val line = st.replace(fD) { "`" + it.groupValues[1].replace("{", "\${") + "`" }
                .replace(fS) { "`" + it.groupValues[1].replace("{", "\${") + "`" }
                .replace(Regex("\\band\\b"), "&&").replace(Regex("\\bor\\b"), "||").replace(Regex("\\bnot\\b"), "!")
            when {
                line.startsWith("def ") && line.endsWith(":") -> { out.append("function ").append(line.removePrefix("def ").removeSuffix(":")).append("{\n"); indents.addLast(ind + 1) }
                line.startsWith("for ") && line.contains(" in ") && line.endsWith(":") -> {
                    val p = line.removePrefix("for ").removeSuffix(":").split(" in ", limit = 2)
                    out.append("for(const ${p[0].trim()} of ${p[1].trim()}){\n"); indents.addLast(ind + 1)
                }
                line.startsWith("if ") && line.endsWith(":") -> { out.append("if(").append(line.removePrefix("if ").removeSuffix(":")).append("){\n"); indents.addLast(ind + 1) }
                line.startsWith("elif ") && line.endsWith(":") -> { out.append("else if(").append(line.removePrefix("elif ").removeSuffix(":")).append("){\n"); indents.addLast(ind + 1) }
                line == "else:" -> { out.append("else{\n"); indents.addLast(ind + 1) }
                else -> out.append(line).append(";\n")
            }
        }
        while (indents.size > 1) { indents.removeLast(); out.append("}\n") }
        return out.toString()
    }
}
