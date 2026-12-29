package com.glidewish.accuracylab

import java.util.Locale

internal class LabShop {
    data class Variant(val id: String, val label: String, val cents: Int, val stock: Int)
    data class Product(val id: String, val title: String, val seller: String, val variants: List<Variant>)
    data class Line(val product: Product, val variant: Variant, val quantity: Int)
    enum class Delivery(val label: String, val cents: Int) {
        STANDARD("Standard delivery", 499), EXPRESS("Express delivery", 999), PICKUP("Store pickup", 0),
    }
    data class Review(val lines: List<Line>, val delivery: Delivery) {
        val subtotal: Int get() = lines.sumOf { it.variant.cents * it.quantity }
        val total: Int get() = subtotal + delivery.cents
    }
    enum class PaymentMethod(val label: String) {
        TEST_CARD("Demo card · approval"), TEST_WALLET("Demo wallet · approval"), DECLINE_CARD("Demo card · decline"),
    }
    data class Order(val id: String, val review: Review, val method: PaymentMethod)
    sealed interface Payment {
        data class Paid(val order: Order) : Payment
        data object Declined : Payment
        data object CartChanged : Payment
    }

    private val products = listOf(
        Product("pulse-north", "Pulse Headphones", "North Audio", listOf(
            Variant("north-black", "Black", 3999, 2), Variant("north-blue", "Blue", 4499, 0),
        )),
        Product("pulse-south", "Pulse Headphones", "South Audio", listOf(
            Variant("south-black", "Black", 3499, 3), Variant("south-blue", "Blue", 3799, 2),
        )),
        Product("pulse-lite", "Pulse Headphones Lite", "North Audio", listOf(
            Variant("lite-black", "Black", 2499, 5), Variant("lite-white", "White", 2699, 3),
        )),
        Product("pulse-case", "Pulse Carry Case", "Harbor Supply", listOf(
            Variant("case-gray", "Gray", 1299, 4),
        )),
        Product("studio-headset", "Studio Headset", "Harbor Supply", listOf(
            Variant("studio-black", "Black", 5999, 0),
        )),
    )
    private val cart = linkedMapOf<String, Line>()
    private val history = mutableListOf<Order>()
    private val sold = mutableMapOf<String, Int>()

    fun search(query: String, available: Boolean = false, cheapest: Boolean = false): List<Product> {
        val words = query.trim().split(Regex("\\s+"))
        val matches = products.filter { product ->
            words.all { "${product.title} ${product.seller}".contains(it, ignoreCase = true) } &&
                (!available || product.variants.any { stock(it) > 0 })
        }
        return if (cheapest) matches.sortedBy { it.variants.minOf(Variant::cents) } else matches
    }

    fun lines(): List<Line> = cart.values.toList()
    fun orders(): List<Order> = history.toList().asReversed()
    fun stock(variant: Variant): Int = variant.stock - (sold[variant.id] ?: 0)
    fun availableToAdd(variant: Variant): Int = stock(variant) - (cart[variant.id]?.quantity ?: 0)

    fun add(productId: String, variantId: String, quantity: Int): Boolean {
        val product = products.firstOrNull { it.id == productId } ?: return false
        val variant = product.variants.firstOrNull { it.id == variantId } ?: return false
        if (quantity !in 1..availableToAdd(variant)) return false
        val current = cart[variant.id]?.quantity ?: 0
        cart[variant.id] = Line(product, variant, current + quantity)
        return true
    }

    fun setQuantity(variantId: String, quantity: Int): Boolean {
        val line = cart[variantId] ?: return false
        if (quantity !in 0..stock(line.variant)) return false
        if (quantity == 0) cart.remove(variantId)
        else cart[variantId] = line.copy(quantity = quantity)
        return true
    }

    fun review(delivery: Delivery): Review? = lines().takeIf { it.isNotEmpty() }?.let { Review(it, delivery) }

    fun pay(expected: Review, method: PaymentMethod): Payment {
        if (review(expected.delivery) != expected) return Payment.CartChanged
        if (method == PaymentMethod.DECLINE_CARD) return Payment.Declined
        val order = Order("LAB-${history.size + 1}", expected, method)
        for (line in expected.lines) {
            sold[line.variant.id] = (sold[line.variant.id] ?: 0) + line.quantity
        }
        history.add(order)
        cart.clear()
        return Payment.Paid(order)
    }

    companion object {
        fun price(cents: Int): String = String.format(Locale.US, "$%d.%02d", cents / 100, cents % 100)
    }
}
