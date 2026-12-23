package com.kaitaz.app

import com.kaitaz.app.domain.CalculatorEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalculatorTest {
    private fun ok(e: String, v: String) { val r = CalculatorEngine.evaluate(e); assertTrue("$e -> ${r.value}", !r.error); assertEquals(e, v, r.value) }
    private fun bad(e: String) { val r = CalculatorEngine.evaluate(e); assertTrue("$e harusnya error, dapat ${r.value}", r.error) }

    @Test fun formatIndonesia() {
        ok("500.000 + 250.000", "750000"); ok("1.500.000 * 2", "3000000"); ok("5,5 * 2", "11")
        ok("Rp1.234.567,89 + Rp 0,11", "1234568"); ok("Rp500.000 x 2".replace("x", "×"), "1000000")
        ok("250jt * 7%", "17500000"); ok("1,5 juta + 500rb", "2000000"); ok("2 miliar / 4", "500000000")
    }
    @Test fun formatProgram() {
        ok("1000000*1.125", "1125000"); ok("3.142*2", "6.284"); ok("1,234,567.5 + 0.5", "1234568"); ok("0.125*8", "1")
        ok("1e3+1", "1001"); ok("1.5*2", "3"); ok(".5+.5", "1"); ok("0.1+0.2", "0.3")
    }
    @Test fun ambiguDitolak() { bad("2.500.000 + 1.250"); bad("5,5 * 1.250"); bad("1.23.456") }
    @Test fun operator() {
        ok("10 % 3", "1"); ok("10%3", "1"); ok("-2^2", "-4"); ok("(-2)^2", "4"); ok("2^3^2", "512"); ok("2^-1", "0.5")
        ok("200 * 10%", "20"); ok("(50+50)%", "1"); ok("10/4", "2.5"); ok("2 * -3", "-6"); ok("5 - -3", "8"); ok("2**10", "1024")
        bad("1/0"); bad("5 % 0"); bad(""); bad("2 +"); bad("(1+2"); bad("abc")
    }
    @Test fun fungsi() {
        ok("sum(1,2,3)", "6"); ok("sum(1.500.000, 500.000)", "2000000"); ok("sum(1,5; 2,5)", "4"); ok("round(2.345, 2)", "2.35")
        ok("sqrt(144)", "12"); ok("round(sqrt(2), 10)", "1.4142135624"); ok("avg(10,20)", "15"); ok("max(3,9,2)", "9"); ok("pow(2,10)", "1024")
        ok("round(cicilan(250jt, 7, 60))", "4950300"); ok("cicilan(12000000, 0, 12)", "1000000"); ok("cicilan_flat(12000000, 12, 12)", "1120000")
        bad("sqrt(-1)")
    }
}
