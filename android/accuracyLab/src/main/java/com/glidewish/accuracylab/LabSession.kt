package com.glidewish.accuracylab

/** Sample state survives navigation between scenarios for the lifetime of the lab process. */
internal class LabSession {
    val chats = LabChats()
    val mail = LabMail()
    val shop = LabShop()
    val files = LabFiles()
    val catalog = LabCatalog()
}
