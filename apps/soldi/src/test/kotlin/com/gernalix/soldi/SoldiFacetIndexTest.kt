package com.gernalix.soldi

import com.gernalix.common.storage.EpochMillis
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SoldiFacetIndexTest {
    private val a = Account("a","Wallet","EUR")
    private val b = Account("b","Wallet","EUR")
    private val fruit = Purchase("fruit","Apples",BigDecimal("2.50"),BigDecimal("3.10"),"p1")
    private val tea = Purchase("tea","Tea",BigDecimal.ONE,BigDecimal("4.10"),"p2")
    private val first = Entry("first","a","Market",BigDecimal("-12.50"),"EUR",1704067200000,
        category="Shopping",merchant="Grove",store="Centre",tags=setOf("Travel","Fresh"),lines=listOf(fruit,tea))
    private val second = first.copy(id="second",atMs=1735689600000,tags=setOf("Travel"),
        lines=listOf(fruit.copy(id="other",quantity=BigDecimal("2.5"))))
    private val bank = Statement("ext","one","Test Bank",first.atMs,first.amount,"EUR","BOOK",
        LocalDate.of(2024,1,1),"Grove")
    private val third = first.copy(id="third",account="b",title="Bakery",merchant="Bakery",
        tags=emptySet(),lines=listOf(tea.copy(id="bread",name="Bread",product="p3")))
    private fun statement(
        rows: List<Statement> = emptyList(), matches: Map<MovementKey,String> = emptyMap(),
        sources: Map<MovementKey,List<SourceRow>> = emptyMap(),
    ) = Statements(emptyList(),rows,emptyList(),mapOf(("ext" to "EUR") to Mapping("a","c1")),
        matches,emptyList(),null,sources)
    private fun index(
        rows: List<Entry>, data: Statements = statement(), refs: FacetSources = FacetSources(),
        cards: List<CardInfo> = emptyList(), profile: String="demo",
    ) = Ledger(profile=profile,profileName="Demo",revision="1",accounts=listOf(a,b),cards=cards,
        entries=rows,transfers=emptyList(),rules=emptyList(),exceptions=emptyMap(),budgets=emptyList(),
        searches=emptyMap(),preferences=emptyMap(),products=mapOf("p1" to "Apples","p2" to "Tea","p3" to "Bread"),
        stores=emptyMap(),categories=emptyList(),tags=emptyList(),subscriptions=emptyList(),receipts=emptyList(),
        owned=emptyList(),documents=emptyList(),banking=data,facetSources=refs).facets

    @Test fun onlyTwoDistinctOwnersEnableLinksAcrossAllDates() {
        val scope=index(listOf(first,second,third))
        fun field(kind: FacetKind) = requireNotNull(scope.payment(first).firstField(kind))
        val account=field(FacetKind.ACCOUNT)
        assertEquals(2,scope.count(account.key))
        assertEquals(listOf(second,first),scope.matching(account.key).payments)
        assertEquals(3,scope.matching(account.key).lines.size)
        assertFalse(scope.isLink(scope.payment(third).firstField(FacetKind.ACCOUNT)))
        assertEquals(listOf("#Travel"),scope.browse("#tra").map { it.display })
        assertEquals(1,scope.browse("#").size)
        assertFalse(scope.isLink(scope.payment(first).single { it.label=="Fresh" }))
        assertTrue(scope.browse("  currency ").any { it.kind==FacetKind.CURRENCY })
        assertFalse(scope.browse("").any { "12.5" in it.label || "3.1" in it.label })
        assertTrue(scope.isLink(field(FacetKind.MERCHANT)))
        assertTrue(scope.isLink(field(FacetKind.SOURCE)))
        assertTrue(scope.isLink(field(FacetKind.TITLE)))
    }

    @Test fun productFiltersOnlyItsLinesAndKeepsParentOnce() {
        val extra=fruit.copy(id="extra",product=null,name=" apples ")
        val payment=first.copy(lines=first.lines+extra)
        val d=index(listOf(payment,second,third))
        val product=requireNotNull(d.line(fruit).firstField(FacetKind.PRODUCT))
        val amount=requireNotNull(d.line(fruit).firstField(FacetKind.QUANTITY))
        assertEquals("2.5",amount.label)
        for (key in listOf(product.key,amount.key)) {
            val result=d.matching(key)
            assertEquals(3,d.count(key))
            assertEquals(listOf(second,payment),result.payments)
            assertEquals(listOf("other","fruit","extra"),result.lines.map { it.item.id })
        }
        assertFalse(d.isLink(d.line(tea).firstField(FacetKind.PRODUCT)))
        assertTrue(d.isLink(d.line(tea).firstField(FacetKind.QUANTITY)))
    }

    @Test fun entityIdentityIsIndependentOfTheLabelAndTypedTextUsesItsOwnScope() {
        val firstRefs=PaymentRefs("t","chain","s1","m1","House")
        val secondRefs=firstRefs.copy(store="s2",macro="m2")
        val storeIds=FacetSources(mapOf(first.id to firstRefs,second.id to secondRefs))
        val c1=CardInfo("c1","Debit","Visa","One Bank","a","1234","","ACTIVE",null)
        val c2=c1.copy(id="c2",bank="Other Bank")
        val one=first.copy(card="c1",counterparty="  Café   Rosa ",notes="Travel")
        val two=second.copy(card="c2",counterparty="CAFE\u0301 Rosa",notes="Other")
        val d=index(listOf(one,two),refs=storeIds,cards=listOf(c1,c2))
        for (kind in listOf(FacetKind.STORE,FacetKind.MACRO,FacetKind.CARD,FacetKind.NOTES)) {
            val value=requireNotNull(d.payment(one).firstField(kind))
            assertFalse(d.isLink(value))
            assertNotEquals(value.key,d.payment(two).firstField(kind)?.key)
        }
        val party=requireNotNull(d.payment(one).firstField(FacetKind.COUNTERPARTY))
        assertTrue(d.isLink(party))
        assertTrue(d.isLink(d.payment(one).firstField(FacetKind.MERCHANT)))
        assertEquals(1,d.browse("travel").size)
        assertFalse(party.toString().contains("Rosa"))
        assertFalse(party.key.toString().contains("rosa"))
    }

    @Test fun archivedVersionsAndMatchedPaymentCountOnceButIndependentMovementCounts() {
        val pending=bank.copy(status="PDNG",seenMs=bank.seenMs-1)
        val source=SourceRow("doc",bank.seenMs,null,0,bank.bank)
        val row=first.copy(card=null)
        val link=mapOf(bank.key to row.id)
        val snapshots=mapOf(bank.key to listOf(source,source.copy(document="old")))
        val raw=requireNotNull(StatementFields.descriptive("payment_method","Contactless"))
        val refs=FacetSources(archive=mapOf(bank.key to setOf(raw)))
        val once=index(listOf(row),statement(listOf(bank,pending),link,snapshots),refs)
        assertTrue(once.browse("").isEmpty())
        assertFalse(once.payment(row).any { it.kind==FacetKind.RAW || it.kind==FacetKind.CARD })
        val other=bank.copy(reference="two")
        val data=statement(listOf(bank,other,pending),link,snapshots+(other.key to listOf(source.copy(position=1))))
        val d=index(listOf(row),data,refs.copy(archive=refs.archive+(other.key to setOf(raw))))
        for (kind in listOf(FacetKind.BANK,FacetKind.STATUS,FacetKind.ACCOUNT,FacetKind.CURRENCY,FacetKind.RAW)) {
            val key=requireNotNull(d.payment(row).firstField(kind)).key
            assertEquals(2,d.count(key))
            assertEquals(listOf(row),d.matching(key).payments)
            assertEquals(listOf(bank.key,other.key),d.matching(key).bank.map{it.key})
        }
        assertEquals("Booked",d.payment(row).firstField(FacetKind.STATUS)?.label)
        assertFalse(d.movement(other).fields.any { it.kind==FacetKind.CARD })
    }

    @Test fun movementClosureDoesNotGiveTheParentOrAProductAnExtraVote() {
        val data=statement(listOf(bank),mapOf(bank.key to first.id))
        val d=index(listOf(first,second),data)
        val key=requireNotNull(d.line(fruit).firstField(FacetKind.PRODUCT)).key
        assertEquals(2,d.count(key))
        assertEquals(listOf(bank.key),d.matching(key).bank.map { it.key })
        assertEquals(2,d.matching(key).lines.size)
        assertEquals(listOf(bank.key),d.matching(d.browse("#").single().key).bank.map { it.key })
        assertFalse(d.isLink(d.movement(bank).fields.firstField(FacetKind.BANK)))
    }

    @Test fun onlyApprovedStatementStringsQualifyAtTheirExactPath() {
        val approved=requireNotNull(StatementFields.descriptive("creditor.name","Corner Shop"))
        assertNotEquals(approved.key, StatementFields.descriptive("debtor.name","Corner Shop")?.key)
        for (path in listOf("transaction_id","iban","identifier.name","amount","balance","transaction_amount.amount",
            "access_token","booking_date","creditor_account.name","reference_number","account_name","unit_price")) {
            assertNull(StatementFields.descriptive(path,"Sample value"))
        }
        for (value in listOf("   ","123456","https://example.invalid","abc@example.invalid","4000 0000 0000 0001",
            "Bearer abc","GB82 WEST 1234 5698 7654 32","x".repeat(121))) {
            assertNull(StatementFields.descriptive("description",value))
        }
        val other=bank.copy(reference="two")
        val row=SourceRow("doc",1,null,0,bank.bank)
        val sources=mapOf(bank.key to listOf(row),other.key to listOf(row.copy(position=1)))
        val refs=FacetSources(archive=mapOf(bank.key to setOf(approved),
            other.key to setOf(requireNotNull(StatementFields.descriptive("debtor.name","Corner Shop")))))
        val data=statement(sources=sources)
        assertFalse(index(emptyList(),data,refs).isLink(approved))
        val updated=index(emptyList(),data,refs.copy(archive=refs.archive+(other.key to setOf(approved))))
        assertTrue(updated.isLink(approved))
        assertTrue(updated.matching(approved.key).bank.all { it.row==null && it.source!=null })
    }

    @Test fun calendarUsesOnlyLocalPaymentTimesAndIsoWeekYears() {
        val dates=listOf(LocalDate.of(2024,12,30),LocalDate.of(2024,12,31),LocalDate.of(2025,1,1))
        val payments=dates.mapIndexed { pos,date ->
            val at=date.atTime(8,15).atZone(java.time.ZoneId.systemDefault()).toInstant()
            first.copy(id="order"+pos,atMs=EpochMillis.from(at),lines=emptyList())
        }
        val index=index(payments,statement(listOf(bank.copy(day=dates.first()))))
        val last=index.payment(payments.last())
        fun part(kind: FacetKind) = requireNotNull(last.firstField(kind))
        assertEquals("2025 · W1",part(FacetKind.WEEK).label)
        assertFalse(index.isLink(part(FacetKind.DATE)))
        assertFalse(index.isLink(part(FacetKind.YEAR)))
        assertFalse(index.isLink(part(FacetKind.MONTH)))
        assertEquals(2,index.count(part(FacetKind.INTERVAL).key))
        assertEquals("08:15",part(FacetKind.TIME).label)
        assertEquals("08:00",part(FacetKind.HOUR).label)
        assertEquals("Morning",part(FacetKind.PERIOD).label)
        for (kind in listOf(FacetKind.TIME,FacetKind.HOUR,FacetKind.PERIOD,FacetKind.WEEK,FacetKind.DAY_TYPE)) {
            val result=index.matching(part(kind).key)
            assertEquals(payments.reversed(),result.payments)
            assertTrue(result.bank.isEmpty())
        }
        val sameDay=first.copy(id="afternoon",atMs=payments.first().atMs+7L*3600000,lines=listOf(fruit))
        val pair=payments.first().copy(lines=listOf(tea))
        val dayIndex=this.index(listOf(sameDay,pair))
        val day=requireNotNull(dayIndex.payment(pair).firstField(FacetKind.DATE))
        assertEquals(listOf(fruit,tea),dayIndex.matching(day.key).lines.map { it.item })
        assertFalse(dayIndex.isLink(dayIndex.payment(pair).firstField(FacetKind.TIME)))
    }

    @Test fun technicalBankDescriptionsAndFullCardNumbersStayOutOfRepeatedValues() {
        val card=CardInfo("debit","Daily","Test","Coast Bank","a","1234","","ACTIVE","4000000000001234")
        val payments=listOf(first.copy(card=card.id),second.copy(card=card.id))
        for (text in listOf("4000000000001234","GB82 WEST 1234 5698 7654 32","one@example.invalid","123456789")) {
            val data=statement(listOf(bank.copy(title=text),bank.copy(reference="two",title=text)))
            val values=index(payments,data,cards=listOf(card)).browse("")
            assertFalse(values.any { it.kind==FacetKind.DESCRIPTION || text in it.label })
            val compact=values.single { it.kind==FacetKind.CARD }
            assertTrue(compact.label.endsWith("•• 1234"))
            assertFalse(compact.label.contains("4000000000001234"))
        }
    }

    @Test fun editedDeletedAndForeignProfilesNeverContributeToTheCurrentSelection() {
        val d=index(listOf(first,second))
        val key=d.browse("#").single().key
        val removed=index(listOf(first,second.copy(deletedMs=second.atMs)))
        val renamed=index(listOf(first,second.copy(tags=setOf("Other"))))
        val foreign=index(listOf(first),profile="other")
        for (snapshot in listOf(removed,renamed,foreign)) {
            assertNull(snapshot.selected(key))
            assertTrue(snapshot.matching(key).payments.isEmpty())
        }
        assertEquals(2,d.matching(key).payments.size)
    }
}
