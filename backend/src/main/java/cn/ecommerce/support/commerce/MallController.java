package cn.ecommerce.support.commerce;

import cn.ecommerce.support.commerce.cart.*;
import cn.ecommerce.support.commerce.catalog.*;
import cn.ecommerce.support.commerce.checkout.*;
import cn.ecommerce.support.commerce.customer.*;
import cn.ecommerce.support.commerce.fulfillment.*;
import cn.ecommerce.support.commerce.inventory.*;
import cn.ecommerce.support.commerce.order.*;
import cn.ecommerce.support.commerce.payment.*;
import cn.ecommerce.support.identity.IdentityService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/mall")
public class MallController {
  private final IdentityService identity;
  private final CatalogService catalog;
  private final AddressService addresses;
  private final CartService cart;
  private final CheckoutService checkout;
  private final MallOrderService orders;
  private final InventoryService inventory;
  private final PaymentService payments;
  private final FulfillmentService fulfillment;

  public MallController(
      IdentityService identity,
      CatalogService catalog,
      AddressService addresses,
      CartService cart,
      CheckoutService checkout,
      MallOrderService orders,
      InventoryService inventory,
      PaymentService payments,
      FulfillmentService fulfillment) {
    this.identity = identity;
    this.catalog = catalog;
    this.addresses = addresses;
    this.cart = cart;
    this.checkout = checkout;
    this.orders = orders;
    this.inventory = inventory;
    this.payments = payments;
    this.fulfillment = fulfillment;
  }

  @GetMapping("/products")
  Object products() {
    return catalog.list(identity.current());
  }

  @PostMapping("/products")
  Object product(@RequestBody CatalogService.ProductInput input) {
    return catalog.create(identity.current(), input);
  }

  @GetMapping("/categories")
  Object categories() {
    return catalog.categories(identity.current());
  }

  public record CategoryInput(String name) {}

  @PostMapping("/categories")
  Object category(@RequestBody CategoryInput input) {
    return catalog.category(identity.current(), input.name());
  }

  public record StatusInput(String status, int version) {}

  @PostMapping("/products/{id}/status")
  void status(@PathVariable String id, @RequestBody StatusInput input) {
    catalog.status(identity.current(), id, input.status(), input.version());
  }

  public record SkuUpdate(long priceMinor, String status, int version) {}

  @PostMapping("/skus/{id}")
  void sku(@PathVariable String id, @RequestBody SkuUpdate input) {
    catalog.updateSku(identity.current(), id, input.priceMinor(), input.status(), input.version());
  }

  public record StockInput(int delta, String requestKey) {}

  @PostMapping("/skus/{id}/stock")
  void stock(@PathVariable String id, @RequestBody StockInput input) {
    inventory.adjust(identity.current(), id, input.delta(), input.requestKey());
  }

  @GetMapping("/inventory/ledger")
  Object ledger() {
    return inventory.ledger(identity.current());
  }

  @GetMapping("/addresses")
  Object addresses() {
    return addresses.list(identity.current());
  }

  @PostMapping("/addresses")
  Object address(@RequestBody AddressService.Input input) {
    return addresses.save(identity.current(), null, input);
  }

  @PostMapping("/addresses/{id}")
  Object updateAddress(@PathVariable String id, @RequestBody AddressService.Input input) {
    return addresses.save(identity.current(), id, input);
  }

  @DeleteMapping("/addresses/{id}")
  void deleteAddress(@PathVariable String id) {
    addresses.delete(identity.current(), id);
  }

  @GetMapping("/cart")
  Object cart() {
    return cart.list(identity.current());
  }

  public record CartInput(String skuId, int quantity) {}

  @PostMapping("/cart")
  void cart(@RequestBody CartInput input) {
    cart.set(identity.current(), input.skuId(), input.quantity());
  }

  @PostMapping("/checkout/quotes")
  Object quote(@RequestBody CheckoutService.Input input) {
    return checkout.quote(identity.current(), input);
  }

  @GetMapping("/policy")
  Object policy() {
    return checkout.policy(identity.current());
  }

  @PostMapping("/policy")
  Object policy(@RequestBody CheckoutService.PolicyInput input) {
    return checkout.savePolicy(identity.current(), input);
  }

  public record OrderInput(String quoteId, String requestKey) {}

  @PostMapping("/orders")
  Object createOrder(@RequestBody OrderInput input) {
    return orders.create(identity.current(), input.quoteId(), input.requestKey());
  }

  @GetMapping("/orders")
  Object orders() {
    return orders.list(identity.current());
  }

  @GetMapping("/orders/{id}")
  Object order(@PathVariable String id) {
    return orders.detail(identity.current(), id);
  }

  @PostMapping("/orders/{id}/cancel")
  Object cancel(@PathVariable String id) {
    return orders.cancel(identity.current(), id);
  }

  @GetMapping("/payment-config")
  Object paymentConfig() {
    return payments.configuration();
  }

  @PostMapping("/orders/{id}/payment")
  Object payment(@PathVariable String id) {
    return payments.create(identity.current(), id);
  }

  @PostMapping("/orders/{id}/payment/{operation}")
  Object operatePayment(@PathVariable String id, @PathVariable String operation) {
    return payments.operate(identity.current(), id, operation);
  }

  public record ShipInput(String carrier, String trackingNo, String requestKey) {}

  @PostMapping("/orders/{id}/shipment")
  Object ship(@PathVariable String id, @RequestBody ShipInput input) {
    return fulfillment.ship(
        identity.current(), id, input.carrier(), input.trackingNo(), input.requestKey());
  }

  @PostMapping("/orders/{id}/received")
  void received(@PathVariable String id) {
    fulfillment.received(identity.current(), id);
  }

  @GetMapping("/operations/{kind}")
  Object operations(@PathVariable String kind) {
    return payments.operations(identity.current(), kind);
  }

  @PostMapping("/payments/{id}/late-refund")
  Object lateRefund(@PathVariable String id) {
    return payments.refundLate(identity.current(), id);
  }

  @PostMapping("/operations/{kind}/{id}/query")
  void queryOperation(@PathVariable String kind, @PathVariable String id) {
    payments.queryByAdmin(identity.current(), kind, id);
  }

  @PostMapping("/payments/callback")
  void callback(
      @RequestHeader("X-Payment-Timestamp") String timestamp,
      @RequestHeader("X-Payment-Signature") String signature,
      @RequestBody String body) {
    payments.callback(timestamp, signature, body);
  }
}
