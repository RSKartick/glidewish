package com.glidewish.accuracylab

import com.glidewish.accuracylab.LabEdgeCases.Case
import com.glidewish.accuracylab.LabFiles.Folder
import com.glidewish.accuracylab.LabShop.Delivery

internal object LabWorkflowCases {
    fun cases(): List<Case> = chatCases() + mailCases() + shopCases() + fileCases() + catalogCases() + calculatorCases()

    private fun chatCases() = listOf(
        Case("chat search exposes lookalike recipients", "mira-patel,mira-patil") {
            LabChats().search("Mira Pat").joinToString(",") { it.id }
        },
        Case("chat empty composer cannot send", "refused") {
            LabChats().send("mira-patel")?.id ?: "refused"
        },
        Case("chat reply cannot refer to a message from another thread", "false") {
            LabChats().reply("mira-patil", "patel-2").toString()
        },
        Case("chat quotes the later of two identical messages", "patel-4") {
            val chats = LabChats()
            chats.reply("mira-patel", "patel-4")
            chats.draft("mira-patel").text = "That works."
            chats.send("mira-patel")?.quote?.id.orEmpty()
        },
        Case("chat sending clears only the selected draft", ",Still drafting") {
            val chats = LabChats()
            chats.draft("mira-patel").text = "Confirmed"
            chats.draft("mira-patil").text = "Still drafting"
            chats.send("mira-patel")
            "${chats.draft("mira-patel").text},${chats.draft("mira-patil").text}"
        },
        Case("chat delete for everyone rejects incoming messages", "false") {
            LabChats().delete("mira-patel", "patel-4", LabChats.DeleteScope.FOR_EVERYONE).toString()
        },
        Case("chat delete for everyone leaves a tombstone", "true,") {
            val chats = LabChats()
            chats.delete("mira-patel", "patel-3", LabChats.DeleteScope.FOR_EVERYONE)
            val deleted = chats.messages("mira-patel").single { it.id == "patel-3" }
            "${deleted.deleted},${deleted.text}"
        },
        Case("chat delete for me leaves the other conversation intact", "false,true") {
            val chats = LabChats()
            chats.delete("mira-patel", "patel-4", LabChats.DeleteScope.FOR_ME)
            "${chats.messages("mira-patel").any { it.id == "patel-4" }}," +
                "${chats.messages("mira-patil").any { it.id == "patil-1" }}"
        },
        Case("chat attaches the exact file after a move in Files", "schedule,Archive,false") {
            val samples = LabSession()
            samples.files.move("schedule", Folder.ARCHIVE)
            samples.chats.attachSample("weekend", samples.files.list(Folder.ARCHIVE, "schedule").single())
            val attachment = samples.chats.send("weekend")?.attachment
            "${attachment?.id},${attachment?.location},${samples.chats.draft("weekend").attachment != null}"
        },
        Case("chat preserves a selected document reference in its sent attachment", "notes.pdf,Device file,true") {
            val chats = LabChats()
            val uri = "content://sample.provider/document/demo"
            chats.attachPicked("weekend", "notes.pdf", uri)
            val attachment = chats.send("weekend")?.attachment
            "${attachment?.name},${attachment?.location},${attachment?.sourceUri == uri}"
        },
        Case("chat forwards one chosen message without changing its source", "true,Meet at 6?,4") {
            val chats = LabChats()
            val forwarded = chats.forward("mira-patel", "patel-4", "weekend")
            "${forwarded?.forwarded},${forwarded?.text},${chats.messages("mira-patel").size}"
        },
        Case("chat keeps star and reaction on one message", "true,Like,false") {
            val chats = LabChats()
            chats.star("mira-patel", "patel-4", true)
            chats.react("mira-patel", "patel-4", "Like")
            val messages = chats.messages("mira-patel").associateBy { it.id }
            "${messages["patel-4"]?.starred},${messages["patel-4"]?.reaction},${messages["patel-2"]?.starred}"
        },
    )

    private fun mailCases() = listOf(
        Case("mail search preserves messages with the same subject", "book-order,coffee-order") {
            LabMail().list(LabMail.Folder.INBOX, "Order confirmation").joinToString(",") { it.id }
        },
        Case("mail marks only the opened message as read", "true,false") {
            val mail = LabMail()
            mail.open("book-order")
            "${mail.message("coffee-order")?.unread},${mail.message("book-order")?.unread}"
        },
        Case("mail reply uses the selected sender and preserves its draft", "orders@paper.example,book-order,true") {
            val mail = LabMail()
            val source = requireNotNull(mail.message("book-order"))
            val draft = mail.compose(source)
            "${draft.to},${draft.replyTo},${draft.id == mail.compose(source).id}"
        },
        Case("mail invalid address leaves the draft unsent", "true,1,0") {
            val mail = LabMail()
            val draft = mail.compose().apply { to = "not an address"; subject = "Hello"; body = "Message" }
            "${mail.send(draft.id) == null},${mail.drafts().size},${mail.list(LabMail.Folder.SENT).size}"
        },
        Case("mail send removes the draft and prevents a duplicate", "1,0,true") {
            val mail = LabMail()
            val draft = mail.compose(requireNotNull(mail.message("time-change"))).apply { body = "5 PM works." }
            requireNotNull(mail.send(draft.id))
            "${mail.list(LabMail.Folder.SENT).size},${mail.drafts().size},${mail.send(draft.id) == null}"
        },
        Case("mail trash restores to the original folder", "TRASH,INBOX") {
            val mail = LabMail()
            mail.trash("time-change")
            val trashed = mail.message("time-change")?.folder
            mail.restore("time-change")
            "$trashed,${mail.message("time-change")?.folder}"
        },
    )

    private fun shopCases() = listOf(
        Case("shop price sort keeps similarly named sellers distinct", "pulse-lite,pulse-south,pulse-north") {
            LabShop().search("Pulse Headphones", cheapest = true).joinToString(",") { it.id }
        },
        Case("shop availability filter removes a sold-out listing", "1,0") {
            val shop = LabShop()
            "${shop.search("Studio Headset").size},${shop.search("Studio Headset", available = true).size}"
        },
        Case("shop rejects sold-out variants and excessive quantities", "false,false,0") {
            val shop = LabShop()
            "${shop.add("pulse-north", "north-blue", 1)},${shop.add("pulse-north", "north-black", 3)},${shop.lines().size}"
        },
        Case("shop keeps two sellers in separate cart lines", "north-black,south-black") {
            val shop = LabShop()
            shop.add("pulse-north", "north-black", 1)
            shop.add("pulse-south", "south-black", 1)
            shop.lines().joinToString(",") { it.variant.id }
        },
        Case("shop total includes quantity and selected delivery", "7998,8997") {
            val shop = LabShop()
            shop.add("pulse-north", "north-black", 2)
            val review = requireNotNull(shop.review(Delivery.EXPRESS))
            "${review.subtotal},${review.total}"
        },
        Case("shop checkout refuses a stale cart review", "refused") {
            val shop = LabShop()
            shop.add("pulse-north", "north-black", 1)
            val original = requireNotNull(shop.review(Delivery.STANDARD))
            shop.setQuantity("north-black", 2)
            (shop.pay(original, LabShop.PaymentMethod.TEST_CARD) as? LabShop.Payment.Paid)?.order?.id ?: "refused"
        },
        Case("shop checkout leaves one receipt and clears the cart", "LAB-1,1,0,true") {
            val shop = LabShop()
            shop.add("pulse-north", "north-black", 1)
            val review = requireNotNull(shop.review(Delivery.PICKUP))
            val order = (shop.pay(review, LabShop.PaymentMethod.TEST_CARD) as? LabShop.Payment.Paid)?.order
            val duplicate = shop.pay(review, LabShop.PaymentMethod.TEST_CARD)
            "${order?.id},${shop.orders().size},${shop.lines().size},${duplicate == LabShop.Payment.CartChanged}"
        },
        Case("shop checkout exhausts only the ordered variant", "0,false,3") {
            val shop = LabShop()
            val (north, south) = shop.search("Pulse Headphones")
            shop.add(north.id, "north-black", 2)
            check(shop.pay(requireNotNull(shop.review(Delivery.PICKUP)), LabShop.PaymentMethod.TEST_CARD) is LabShop.Payment.Paid)
            "${shop.stock(north.variants.first())},${shop.add(north.id, "north-black", 1)}," +
                "${shop.stock(south.variants.first())}"
        },
        Case("shop cart capacity reflects items already added", "1,0,false,2") {
            val shop = LabShop()
            val product = shop.search("North Audio").first()
            val variant = product.variants.first()
            shop.add(product.id, variant.id, 1)
            val remaining = shop.availableToAdd(variant)
            shop.add(product.id, variant.id, 1)
            "$remaining,${shop.availableToAdd(variant)},${shop.add(product.id, variant.id, 1)},${shop.lines().single().quantity}"
        },
        Case("shop declined demo payment preserves cart stock and permits a retry", "true,1,0,TEST_WALLET") {
            val shop = LabShop()
            shop.add("pulse-north", "north-black", 1)
            val review = requireNotNull(shop.review(Delivery.PICKUP))
            val declined = shop.pay(review, LabShop.PaymentMethod.DECLINE_CARD) == LabShop.Payment.Declined
            val before = "$declined,${shop.lines().size},${shop.orders().size}"
            val paid = shop.pay(review, LabShop.PaymentMethod.TEST_WALLET) as? LabShop.Payment.Paid
            "$before,${paid?.order?.method}"
        },
    )

    private fun fileCases() = listOf(
        Case("files distinguish same names in separate folders", "download-receipt,document-receipt") {
            val files = LabFiles()
            "${files.list(Folder.DOWNLOADS, "receipt").single().id},${files.list(Folder.DOCUMENTS, "receipt").single().id}"
        },
        Case("files refuse to overwrite a same-named file", "false,DOWNLOADS") {
            val files = LabFiles()
            "${files.move("download-receipt", Folder.DOCUMENTS)},${files.find("download-receipt")?.folder}"
        },
        Case("files rename then move retains the original file identity", "true,true,rental-receipt.pdf") {
            val files = LabFiles()
            val renamed = files.rename("download-receipt", "rental-receipt.pdf")
            val moved = files.move("download-receipt", Folder.DOCUMENTS)
            "$renamed,$moved,${files.list(Folder.DOCUMENTS, "rental").single().name}"
        },
        Case("files reject a folder path as a name", "false") {
            LabFiles().rename("schedule", "../outside.txt").toString()
        },
        Case("files restore trashed items to their origin", "TRASH,DOWNLOADS") {
            val files = LabFiles()
            files.trash("schedule")
            val before = files.find("schedule")?.folder
            files.restore("schedule")
            "$before,${files.find("schedule")?.folder}"
        },
        Case("files restore refuses a name collision", "false,TRASH") {
            val files = LabFiles()
            files.trash("document-receipt")
            files.move("download-receipt", Folder.DOCUMENTS)
            "${files.restore("document-receipt")},${files.find("document-receipt")?.folder}"
        },
    )

    private fun catalogCases() = listOf(
        Case("discover shows more than installed apps and filters categories", "true,true,true") {
            val catalog = LabCatalog()
            "${catalog.discover().size >= 15},${catalog.installedEntries().size >= 3}," +
                "${catalog.discover("Games").let { games -> games.size >= 3 && games.all { it.category == "Games" } }}"
        },
        Case("catalog update advances the installed version only once", "1,true,2,false") {
            val catalog = LabCatalog()
            val entry = catalog.search("Café Map").single()
            "${catalog.version(entry)},${catalog.update(entry)},${catalog.version(entry)},${catalog.update(entry)}"
        },
        Case("catalog uninstall preserves the other publisher", "true,false,true") {
            val catalog = LabCatalog()
            val (north, south) = catalog.search("Orbit Notes")
            catalog.install(north)
            catalog.install(south)
            "${catalog.uninstall(north)},${catalog.isInstalled(north)},${catalog.isInstalled(south)}"
        },
    )

    private fun calculatorCases() = listOf(
        Case("calculator multiplication takes precedence", "14") { LabCalculator.evaluate("2+3×4").orEmpty() },
        Case("calculator parentheses override precedence", "20") { LabCalculator.evaluate("(2+3)×4").orEmpty() },
        Case("calculator decimal and percentage", "0.25") { LabCalculator.evaluate("50%×0.5").orEmpty() },
        Case("calculator divides by zero safely", "refused") { LabCalculator.evaluate("6÷0") ?: "refused" },
        Case("calculator accepts unary negative and backspace", "-4") {
            val calculator = LabCalculator()
            listOf("AC", "−", "8", "÷", "2", "9", "⌫", "=").forEach(calculator::press)
            calculator.result.orEmpty()
        },
    )
}
