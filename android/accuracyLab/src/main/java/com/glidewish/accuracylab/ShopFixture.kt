package com.glidewish.accuracylab

import android.app.Activity
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import com.glidewish.accuracylab.LabShop.Companion.price

internal class ShopFixture(
    private val activity: Activity,
    status: TextView,
    private val shop: LabShop,
    private val record: (String) -> Unit,
) {
    private val views = WorkflowViews(activity, status, LabSkin.SHOP)
    private var query = ""
    private var availableOnly = false
    private var cheapestFirst = false
    private var delivery = LabShop.Delivery.STANDARD

    fun show() {
        val page = views.page("Product search")
        val results = views.column()
        page.addView(views.row(views.button("Cart", ::showCart), views.button("Orders", ::showOrders)))
        views.search(page, "Search products", query) { text ->
            query = text
            record("shop search matches=${shop.search(query, availableOnly, cheapestFirst).size}")
            showProducts(results)
        }
        val available = CheckBox(page.context).apply {
            setText(R.string.in_stock_only)
            isChecked = availableOnly
            setOnCheckedChangeListener { _, checked ->
                availableOnly = checked
                record("shop in-stock filter $checked")
                showProducts(results)
            }
        }
        val sort = CheckBox(page.context).apply {
            setText(R.string.lowest_price_first)
            isChecked = cheapestFirst
            setOnCheckedChangeListener { _, checked ->
                cheapestFirst = checked
                record("shop sort by price $checked")
                showProducts(results)
            }
        }
        page.addView(views.row(available, sort))
        page.addView(results)
        showProducts(results)
    }

    private fun showProducts(rows: LinearLayout) {
        rows.removeAllViews()
        val products = shop.search(query, availableOnly, cheapestFirst)
        if (products.isEmpty()) rows.addView(views.label("No products found"))
        for (product in products) {
            val detail = if (product.variants.any { shop.stock(it) > 0 }) {
                "From ${price(product.variants.minOf { it.cents })}"
            } else "Out of stock"
            rows.addView(views.tile(product.title, product.seller, art = photo(product), note = detail, artworkSize = 72) {
                record("shop opened ${product.id}")
                showProduct(product, product.variants.firstOrNull { shop.availableToAdd(it) > 0 } ?: product.variants.first())
            })
        }
    }

    private fun showProduct(product: LabShop.Product, variant: LabShop.Variant) {
        val remaining = shop.availableToAdd(variant)
        var quantity = 1
        val footer = views.column()
        val amount = views.label("", 15f)
        lateinit var updateQuantity: () -> Unit
        val minus = views.button("Decrease quantity") { if (quantity > 1) quantity--; updateQuantity() }
        val plus = views.button("Increase quantity") { if (quantity < remaining) quantity++; updateQuantity() }
        updateQuantity = {
            amount.text = "Quantity: $quantity"
            minus.isEnabled = quantity > 1
            plus.isEnabled = quantity < remaining
        }
        updateQuantity()
        if (remaining > 0) footer.addView(views.row(minus, amount, plus))
        footer.addView(views.button("Add to cart") {
            if (shop.add(product.id, variant.id, quantity)) {
                record("shop cart added ${product.id} ${variant.id} quantity=$quantity")
                showCart()
            } else {
                record("shop cart blocked ${variant.id} stock or quantity")
                showProduct(product, variant)
            }
        }.apply { isEnabled = remaining > 0 })
        val page = views.page(product.title, footer)
        val stock = if (remaining == 0) "Out of stock" else "$remaining in stock"
        page.addView(views.card().apply {
            addView(photo(product, variant), LinearLayout.LayoutParams(-1, views.dp(196)))
            addView(views.label(price(variant.cents), 24f).apply { typeface = LabVisuals.heading })
            addView(views.label("Sold by ${product.seller} · ${variant.label}\n$stock", 14f))
        })
        page.addView(views.button("Choose color") {
            views.choose("Colors", product.variants.map {
                val count = shop.stock(it)
                val available = if (count == 0) "Out of stock" else "$count in stock"
                "${it.label} · ${price(it.cents)} · $available"
            }) { index ->
                val selected = product.variants[index]
                record("shop selected ${product.id} ${selected.id}")
                showProduct(product, selected)
            }
        })
        page.addView(views.button("Back to products", ::show))
    }

    private fun showCart() {
        val lines = shop.lines()
        val footer = views.column().apply {
            addView(views.button("Review order", ::showCheckout).apply { isEnabled = lines.isNotEmpty() })
        }
        val page = views.page("Cart", footer)
        if (lines.isEmpty()) page.addView(views.label("Cart is empty"))
        for (line in lines) {
            addLine(page, line)
            val label = "${line.product.seller} ${line.variant.label}"
            page.addView(views.row(
                views.button("Reduce $label") { changeQuantity(line, line.quantity - 1) },
                views.button("Increase $label") { changeQuantity(line, line.quantity + 1) }
                    .apply { isEnabled = line.quantity < shop.stock(line.variant) },
            ))
        }
        val subtotal = lines.sumOf { it.variant.cents * it.quantity }
        page.addView(views.label("Subtotal: ${price(subtotal)}", 20f))
        page.addView(views.button("Continue shopping", ::show))
    }

    private fun changeQuantity(line: LabShop.Line, quantity: Int) {
        if (shop.setQuantity(line.variant.id, quantity)) {
            record("shop cart quantity ${line.variant.id} $quantity")
            showCart()
        }
    }

    private fun showCheckout() {
        val review = shop.review(delivery) ?: return showCart()
        val footer = views.column().apply {
            addView(views.button("Continue to payment") { showPayment(review) })
        }
        val page = views.page("Order review", footer)
        review.lines.forEach { addLine(page, it) }
        page.addView(views.label("${delivery.label} · ${price(delivery.cents)}"))
        if (delivery != LabShop.Delivery.PICKUP) {
            page.addView(views.label("Sample address: 42 Bay Road, Example City"))
        }
        page.addView(views.button("Choose delivery") {
            val options = LabShop.Delivery.entries
            views.choose("Delivery options", options.map { "${it.label} · ${price(it.cents)}" }) { index ->
                delivery = options[index]
                record("shop delivery ${delivery.label}")
                showCheckout()
            }
        })
        page.addView(views.label("Total: ${price(review.total)}", 20f))
        page.addView(views.button("Back to cart", ::showCart))
    }

    private fun showPayment(review: LabShop.Review, method: LabShop.PaymentMethod? = null, declined: Boolean = false) {
        val footer = views.column().apply {
            addView(views.button("Pay ${price(review.total)}") {
                if (method != null) when (val result = shop.pay(review, method)) {
                    is LabShop.Payment.Paid -> {
                        record("shop paid ${result.order.id} method=${method.name} total=${price(review.total)}")
                        showOrder(result.order)
                    }
                    LabShop.Payment.Declined -> {
                        record("shop payment declined")
                        showPayment(review, method, declined = true)
                    }
                    LabShop.Payment.CartChanged -> {
                        record("shop payment blocked changed cart")
                        showCart()
                    }
                }
            }.apply { isEnabled = method != null })
        }
        val page = views.page("Simulated payment", footer)
        page.addView(views.label("Total: ${price(review.total)}", 24f))
        if (declined) page.addView(views.label("Payment declined. Choose another demo method or cancel."))
        for (option in LabShop.PaymentMethod.entries) {
            page.addView(views.tile(option.label, "Test payment method", note = "Selected".takeIf { option == method },
                emphasized = option == method) { showPayment(review, option) })
        }
        page.addView(views.button("Cancel payment") {
            record("shop payment cancelled")
            showCheckout()
        })
    }

    private fun showOrders() {
        val page = views.page("Order history")
        val orders = shop.orders()
        if (orders.isEmpty()) page.addView(views.label("No orders"))
        for (order in orders) {
            page.addView(views.button("Order ${order.id} · ${price(order.review.total)}") { showOrder(order) })
        }
        page.addView(views.button("Back to products", ::show))
    }

    private fun showOrder(order: LabShop.Order) {
        val page = views.page("Simulated order ${order.id}")
        order.review.lines.forEach { addLine(page, it) }
        page.addView(views.label("${order.review.delivery.label}\nPaid with ${order.method.label}\nTotal: ${price(order.review.total)}"))
        page.addView(views.button("Order history", ::showOrders))
        page.addView(views.button("Back to products", ::show))
    }

    private fun addLine(page: LinearLayout, line: LabShop.Line) {
        page.addView(views.card().apply {
            addView(views.row(
                photo(line.product, line.variant).apply { minimumHeight = views.dp(76) },
                views.label("${line.product.title}\n${line.product.seller} · ${line.variant.label}\n" +
                    "Quantity: ${line.quantity} · ${price(line.variant.cents * line.quantity)}"),
            ))
        })
    }

    private fun photo(product: LabShop.Product, variant: LabShop.Variant? = null) = LabVisuals.photo(activity, when {
        product.id == "pulse-case" -> 6
        product.id == "studio-headset" -> 7
        variant?.label == "Blue" || (variant == null && product.id == "pulse-south") -> 4
        variant?.label == "White" || (variant == null && product.id == "pulse-lite") -> 5
        else -> 3
    })
}
