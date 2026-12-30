package com.gernalix.soldi

import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class FinanceTest {
    @Test fun chooseLatestOccurrenceOfTheRightSignWithoutTakingATransferOrDeletedRow(){
        val e=Entry(id="recent",account="one",title="Cafe",amount=decimal("-1.50"),currency="EUR",atMs=37L,
            receipt=true,notes="Checked",tags=setOf("Breakfast"))
        val earlier=e.copy(id="older",atMs=21,account="two")
        val incoming=e.copy(id="income",atMs=41,amount=decimal("1.50"))
        val list=listOf(e,incoming,e.copy(id="deleted",atMs=40,deletedMs=45L),e.copy(id="moved",atMs=38),earlier)
        assertSame(e,list.latestPaymentTemplate("Cafe",false,setOf("moved")))
        assertSame(incoming,list.latestPaymentTemplate("Cafe",true,setOf("moved")))
        assertNull(list.latestPaymentTemplate("Cafe bar",false,setOf("moved")))
        val tied=e.copy(id="winner",account="other")
        assertSame(tied,listOf(tied,e).latestPaymentTemplate("Cafe",false,emptySet()))
        assertSame(tied,listOf(e,tied).latestPaymentTemplate("Cafe",false,emptySet()))
    }

    @Test fun scheduleFromTransferKeepsAmountsAndRestoresTheLongMonthDay() {
        val today=LocalDate.of(2026,1,31)
        val sent=Entry(id="a",account="source",title="Exchange",amount=decimal("-10"),currency="EUR",
            atMs=today.midnight(),tags=setOf("Trip"),notes="Travel")
        val received=sent.copy(id="b",account="target",currency="DKK",amount=decimal("73.5"))
        val pair=Transfer(source="a",target="b",quote=decimal("7.5"),fee=decimal("0.2"),feeCurrency="EUR")
        val next=sent.scheduleAfter(today,pair,received)
        assertEquals("target",next.target)
        assertEquals(received.amount,next.received)
        assertEquals(pair.fee,next.fee)
        assertEquals(sent.notes,next.notes)
        assertEquals(sent.tags,next.tags)
        assertEquals(listOf(LocalDate.of(2026,2,28),LocalDate.of(2026,3,31)),next.dates(today,today.plusMonths(2)))
        assertNull(sent.scheduleAfter(today).received)
        assertThrows(IllegalArgumentException::class.java){received.scheduleAfter(today,pair,sent)}
    }

    @Test fun exactDecimalInputAndSplitIncludeRemainders() {
        assertEquals("123.456789012345",decimal("123,456789012345").exact())
        for(bad in listOf("1,234.56","NaN","2E8",".","1.0000000000001","--2")) {
            assertThrows(IllegalArgumentException::class.java){decimal(bad)}
        }
        for(text in listOf("-10.01","12.29","201.3165001","-1.11")) {
            for(n in listOf(2,3,7,10)) {
                val total=decimal(text)
                val payments=splitAmount(total,"EUR",n)
                assertEquals(n,payments.size)
                assertEquals(0,total.compareTo(payments.fold(BigDecimal.ZERO,BigDecimal::add)))
                assertTrue(payments.all{ it.signum()==total.signum() })
            }
        }
        assertEquals(listOf("-3.34","-3.34","-3.33"),splitAmount(decimal("-10.01"),"EUR",3).map{it.exact()})
        assertThrows(IllegalArgumentException::class.java){splitAmount(decimal("0.01"),"EUR",3)}
    }

    private fun anchor(date:String,kind:Cadence=Cadence.MONTHLY) = Rule(title="Rent",account="one",amount=-BigDecimal.ONE,
        currency="EUR",start=LocalDate.parse(date),cadence=kind)

    @Test fun shortMonthsWeekendsLeapYearsAndPreciseEndDate() {
        val start=LocalDate.parse("2028-01-30")
        val end=LocalDate.parse("2028-03-31")
        val base=anchor("2028-01-31")
        assertEquals(listOf(31,29,31),base.dates(start,end).map{it.dayOfMonth})
        assertTrue(base.copy(enabled=false).dates(start,end).isEmpty())
        assertEquals(2,base.copy(end=end.minusDays(1)).dates(start,end).size)
        assertTrue(base.copy(lastWeekday=true).dates(start,end.plusMonths(12)).all{it.dayOfWeek.value<=5})
        assertEquals(listOf(29,28,28,28,29),anchor("2028-02-29",Cadence.YEARLY).dates(start,end.plusYears(4)).map{it.dayOfMonth})
        assertTrue(anchor("2027-01-03",Cadence.WEEKLY).dates(start,end).all{it.dayOfWeek.value==7})
    }

    @Test fun civilDaysDoNotAssume24Hours() {
        val zone=ZoneId.of("Europe/Rome")
        for((date,hours) in listOf("2026-03-29" to 23L,"2026-10-25" to 25L)) {
            val day=LocalDate.parse(date)
            assertEquals(hours*3600000,day.plusDays(1).midnight(zone)-day.midnight(zone))
            assertEquals(day,day.midnight(zone).local(zone).toLocalDate())
        }
    }

    @Test fun differentLineTotalsNeverChangeThePostedPayment() {
        val order=Entry(account="one",title="Groceries",amount=decimal("-22.41"),currency="EUR",atMs=2500,
            lines=listOf(Purchase(name="Fruit",quantity=decimal("1.8"),price=decimal("2.37"))),
            attachments=listOf(Attachment("photo","a",null,"file","Receipt","image/png",543)))
        assertEquals("4.266",order.linesTotal.exact())
        val repeated=order.repeated(5000)
        assertNotEquals(order.id,repeated.id)
        assertNotEquals(order.lines.first().id,repeated.lines.first().id)
        assertTrue(repeated.attachments.isEmpty())
        assertEquals(order.amount,repeated.amount)
    }

    @Test fun scannerProducesAnEditableDraftOnly() {
        val raw="Green Basket\nOrange  3,99\nCoffee  4,21\nTOTAL  8,25\nVISA"
        val draft=ReceiptParser().parse(raw)
        assertEquals(0,decimal("8.25").compareTo(decimal(requireNotNull(draft.total))))
        assertTrue(draft.lines.isNotEmpty())
        val a=Account(name="Travel EUR",currency="EUR")
        val b=Account(name="Travel DKK",currency="DKK")
        val quote=requireNotNull(RevolutScreenshotParser.parse("-100.00 EUR\n+741.00 DKK\n1 EUR = 7.46 DKK",listOf(a,b)))
        assertEquals(a.id,quote.sourceAccountId)
        assertEquals(b.id,quote.targetAccountId)
        assertEquals("7.46",quote.quotedRate)
        assertNull(RevolutScreenshotParser.parse("Coffee 10 EUR",listOf(a,b)))
    }

    @Test fun subscriptionRenewalKeepsItsAnchorAndExactPrice() {
        val rows=PlaySubscriptionJson.parse("""[{"doc":{"docid":"plan","title":"Music"},"state":"ACTIVE",
            "pricing":{"priceMicros":"9990000","currencyCode":"EUR","period":"P1M"},
            "renewalDate":"2028-01-31T12:00:00Z"}]""")
        val row=rows.single()
        assertEquals("119.88",row.annualCost()?.exact())
        assertEquals(listOf(31,29,31),row.renewalDates(LocalDate.parse("2028-01-01"),LocalDate.parse("2028-03-31"),
            ZoneId.of("UTC")).map{it.dayOfMonth})
    }

    @Test fun alertRequiresTwoMatchingObservationsAndAvoidsRepeats() {
        val first=setOf("one")
        val second=setOf("two")
        val empty=DifferenceState()
        assertTrue(empty.pending(first).isEmpty())
        val pending=empty.after(first,false)
        assertTrue(pending.pending(second).isEmpty())
        assertEquals(first,pending.pending(first))
        val denied=pending.after(first,false)
        assertEquals(first,denied.pending(first))
        val notified=denied.after(first,true)
        assertTrue(notified.pending(first).isEmpty())
        assertEquals(empty,notified.after(emptySet(),false))
        val next=notified.after(first+second,false)
        assertEquals(second,next.pending(first+second))
    }
}
