package dev.local.expenses

import org.junit.Assert.*
import org.junit.Test

class CurrencyTest {
    @Test fun separateDatabasesAndFormatting(){
        assertEquals("expenses.db",LedgerCurrency.UAH.database)
        assertNotEquals(LedgerCurrency.UAH.database,LedgerCurrency.EUR.database)
        assertEquals("100.50 €",LedgerCurrency.EUR.money(10050))
        assertEquals("-42 ₴",LedgerCurrency.UAH.money(-4200))
    }

    @Test fun rejectCrossCurrencyImports(){
        for(currency in LedgerCurrency.entries){
            val file="calculations-2026-${currency.name}.ods"
            assertEquals(2026,importYear(file,currency))
            val other=LedgerCurrency.entries.single { it!=currency }
            assertThrows(CurrencyMismatch::class.java){importYear(file,other)}
        }
        assertEquals(2026,importYear("calculations-2026.ods",LedgerCurrency.UAH))
        assertThrows(CurrencyMismatch::class.java){importYear("calculations-2026.ods",LedgerCurrency.EUR)}
        assertThrows(IllegalArgumentException::class.java){importYear("calculations-2026-USD.ods",LedgerCurrency.EUR)}
    }
}
