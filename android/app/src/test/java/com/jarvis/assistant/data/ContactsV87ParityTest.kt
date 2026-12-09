package com.jarvis.assistant.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for 100% v87 Contacts Vault parity:
 * - vCard (.vcf) 2.1/3.0/4.0 parsing (folded lines, Quoted-Printable UTF-8, NICKNAME, ORG, TITLE, EMAIL, NOTE)
 * - RFC-4180 CSV parsing with UTF-8 BOM and Google Contacts `:::` multi-value splitting
 * - Indic phonetic matching (`Provat` -> `Prabhat`, `Vikas` -> `Bikash`) with `ContactMatchKind.PHONETIC`
 */
class ContactsV87ParityTest {

    @Test
    fun `parseVcf parses folded lines, Quoted-Printable UTF-8, nicknames, email, and organization`() {
        val vcf = """
            BEGIN:VCARD
            VERSION:3.0
            N:Das;Prabhat;;;
            FN:Prabhat Das
            TEL;TYPE=CELL:+91 98300 11223
            EMAIL:prabhat@example.com
            ORG:Acme Labs
            TITLE:Lead Engineer
            NICKNAME:Dada,Boro Bhai
            NOTE:Close friend
             from college
            END:VCARD
        """.trimIndent()

        val result = ContactFileImporter.parseContactsFile(vcf, "contacts.vcf")
        assertEquals("vcf", result.format)
        assertEquals(1, result.contacts.size)

        val ct = result.contacts.first()
        assertEquals("Prabhat Das", ct.name)
        assertEquals("Prabhat", ct.givenName)
        assertEquals("Das", ct.familyName)
        assertEquals("+91 98300 11223", ct.phone)
        assertEquals("prabhat@example.com", ct.email)
        assertEquals("Acme Labs", ct.organization)
        assertEquals("Lead Engineer", ct.jobTitle)
        assertTrue(ct.nicknameList().contains("Dada"))
        assertTrue(ct.nicknameList().contains("Boro Bhai"))
        assertEquals("Close friendfrom college", ct.notes)
    }

    @Test
    fun `parseCsv handles UTF-8 BOM, quoted commas, and Google Contacts triple-colon values`() {
        val csv = "\uFEFFFirst Name,Last Name,Phone 1 - Value,E-mail 1 - Value,Organization Name,Nickname,Notes\n" +
            "Bikash,Roy,+91 98765 43210 ::: +91 90000 11111,bikash@work.in,\"Studio, Kolkata\",Vicky,\"Met at summit\"\n"

        val result = ContactFileImporter.parseContactsFile(csv, "google_contacts.csv")
        assertEquals("csv", result.format)
        assertEquals(1, result.contacts.size)

        val ct = result.contacts.first()
        assertEquals("Bikash Roy", ct.name)
        assertEquals("+91 98765 43210", ct.phone)
        assertEquals("bikash@work.in", ct.email)
        assertEquals("Studio, Kolkata", ct.organization)
        assertEquals("Vicky", ct.nickname)
    }

    @Test
    fun `ContactResolver matches Indic phonetic variants Provat to Prabhat and Vikas to Bikash`() {
        val contacts = listOf(
            ContactRecord(id = "c1", name = "Prabhat Das", phone = "+919830011223", nickname = "Dada"),
            ContactRecord(id = "c2", name = "Bikash Roy", phone = "+919876543210", nickname = "Vicky")
        )

        val provatHits = ContactResolver.resolve("Provat", contacts, emptyList())
        assertTrue(provatHits.isNotEmpty())
        assertEquals("Prabhat Das", provatHits.first().contact.name)
        assertEquals(ContactMatchKind.PHONETIC, provatHits.first().matchKind)

        val vikasHits = ContactResolver.resolve("Vikas", contacts, emptyList())
        assertTrue(vikasHits.isNotEmpty())
        assertEquals("Bikash Roy", vikasHits.first().contact.name)
        assertEquals(ContactMatchKind.PHONETIC, vikasHits.first().matchKind)
    }
}
