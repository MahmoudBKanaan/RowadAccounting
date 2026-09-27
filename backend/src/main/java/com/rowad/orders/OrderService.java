package com.rowad.orders;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.PolicyDecision;
import com.rowad.identity.PolicyCommandGuard;
import com.rowad.notifications.DomainEventWriter;
import com.rowad.notifications.EventEnvelope;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.orders.pricing.PricedLine;
import com.rowad.orders.pricing.PricedOrder;
import com.rowad.orders.pricing.PricingModeResolver;
import com.rowad.shared.api.MoneyAmount;
import com.rowad.shared.api.OrderCreateRequestDto;
import com.rowad.shared.api.OrderItemRequestDto;
import com.rowad.shared.api.QuantityAmount;
import com.rowad.shared.api.UtcTimestamp;
import com.rowad.shared.commands.CommandOperation;
import com.rowad.shared.commands.CommandResult;
import com.rowad.shared.commands.IdempotencyService;
import com.rowad.shared.validation.PhoneNormalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** The idempotency claim, number, aggregate and event share one commit. */
@Service
public class OrderService {
    private final IdempotencyService commands;
    private final AuthorizationPolicy authorization;
    private final PricingModeResolver pricing;
    private final OrderNumberService numbers;
    private final OrderRepository orders;
    private final OrderCatalogUsageRepository catalogUsage;
    private final OrderPolicy policy;
    private final DomainEventWriter events;
    private final PolicyCommandGuard guard;
    private final BusinessMutationInterceptor mutations;
    private final ObjectMapper json;

    public OrderService(IdempotencyService commands, AuthorizationPolicy authorization,
            PricingModeResolver pricing, OrderNumberService numbers, OrderRepository orders,
            OrderCatalogUsageRepository catalogUsage,
            OrderPolicy policy, DomainEventWriter events, PolicyCommandGuard guard,
            BusinessMutationInterceptor mutations, ObjectMapper json) {
        this.commands = commands;
        this.authorization = authorization;
        this.pricing = pricing;
        this.numbers = numbers;
        this.orders = orders;
        this.catalogUsage = catalogUsage;
        this.policy = policy;
        this.events = events;
        this.guard = guard;
        this.mutations = mutations;
        this.json = json;
    }

    @Transactional
    public void delete(UUID id, long expectedVersion) {
        mutations.admit();
        OrderPolicy.Facts locked = guard.requireOrder(id, OrderPolicy.Action.DELETE,
                expectedVersion);
        orders.deleteDraft(id, locked.createdBy(), expectedVersion);
        events.write(DomainEventWriter.Type.ORDER_DELETED, id, expectedVersion + 1,
                locked.createdBy(), EventEnvelope.RecipientScope.OWNER, null, null);
        // The PostgreSQL sequence is deliberately untouched; this number is never recycled.
    }

    public record Line(int position, UUID catalogItemId, long catalogVersion,
            String categoryCode, String categoryNameAr, String kind, String nameAr,
            String unit, MoneyAmount catalogUnitGross, MoneyAmount appliedUnitGross,
            QuantityAmount quantity, String note, int vatRatePercent,
            MoneyAmount grossBeforeDiscount, MoneyAmount discountAmount,
            MoneyAmount netAmount, MoneyAmount vatAmount, MoneyAmount grossAfterDiscount) {}

    public record ActionHint(String name, boolean permitted, String reason) {
        static ActionHint from(PolicyDecision decision) {
            return new ActionHint(decision.name(), decision.permitted(), decision.reason());
        }
    }

    public record CreatedOrder(UUID id, OrderNumber number, UUID createdBy,
            String customerName, String customerPhone, String buyerVatNumber,
            String buyerAddress, String status, String pricingMode, int discountPercent,
            List<Line> lines, MoneyAmount totalBeforeDiscount,
            MoneyAmount discountAmount, MoneyAmount netAmount, MoneyAmount vatAmount,
            MoneyAmount grossTotal, UtcTimestamp createdAt, UtcTimestamp updatedAt,
            long version, List<ActionHint> availableActions) {
        public CreatedOrder {
            lines = List.copyOf(lines);
            availableActions = List.copyOf(availableActions);
        }
    }

    public record UpdatedOrder(UUID id, OrderNumber number, MoneyAmount netAmount,
            MoneyAmount vatAmount, MoneyAmount grossTotal, UtcTimestamp updatedAt,
            long version, List<ActionHint> availableActions) {
        public UpdatedOrder { availableActions = List.copyOf(availableActions); }
    }

    @Transactional
    public UpdatedOrder update(UUID id, long expectedVersion, OrderUpdateRequest request) {
        if (request == null || request.items() == null || request.items().isEmpty()
                || request.items().size() > 100 || request.pricingMode() == null
                || request.discountPercent() == null) {
            throw BusinessRuleException.invalidInput("ORDER_INPUT_INVALID",
                    "أكمل بيانات الطلب وأضف بنداً واحداً إلى ١٠٠ بند.");
        }
        BuyerBilling buyer = BuyerBilling.normalize(request.billingType(),
                request.buyerVatNumber(), request.buyerAddress(), request.buyerIdType(),
                request.buyerIdNumber(), request.buyerStreet(), request.buyerBuildingNumber(),
                request.buyerDistrict(), request.buyerCity(), request.buyerPostalCode(),
                request.buyerCountryCode());
        String customerName = requiredCustomerName(request.customerName(), buyer.billingType());
        String phone = requiredCustomerPhone(request.customerPhone());
        // This lock serializes edits with issue/payment commands and remains held to commit.
        guard.requireOrder(id, OrderPolicy.Action.UPDATE, expectedVersion);
        PricingMode mode;
        try { mode = PricingMode.valueOf(request.pricingMode()); }
        catch (IllegalArgumentException invalid) {
            throw BusinessRuleException.invalidInput("PRICING_MODE_INVALID",
                    "طريقة التسعير غير صالحة.");
        }
        List<PricingModeResolver.LineSelection> selections = new ArrayList<>(request.items().size());
        List<String> notes = new ArrayList<>(request.items().size());
        List<UUID> retainedIds = new ArrayList<>(request.items().size());
        for (OrderUpdateRequest.Line item : request.items()) {
            if (item == null || item.catalogItemId() == null || item.quantity() == null) {
                throw BusinessRuleException.invalidInput("ORDER_LINE_INVALID",
                        "مرجع المنتج وكميته مطلوبان لكل بند.");
            }
            retainedIds.add(item.savedLineId());
            notes.add(optional(item.note()));
            selections.add(new PricingModeResolver.LineSelection(item.catalogItemId(),
                    item.savedLineId(), item.catalogVersion(), item.quantity().value(),
                    item.unitPriceGross() == null ? null : item.unitPriceGross().value(),
                    item.refreshCatalog(), item.configuration()));
        }
        PricingModeResolver.Preview calculated = pricing.forEligibleEdit(id,
                expectedVersion, mode, request.discountPercent(), selections);
        var actor = authorization.currentActor();
        PricedOrder totals = calculated.totals();
        OrderRepository.Updated saved = orders.replaceDraft(id, expectedVersion, actor.id(),
                customerName, phone, buyer,
                totals, calculated.snapshots(), notes, retainedIds);
        events.write(DomainEventWriter.Type.ORDER_UPDATED, id, saved.version(),
                actor.id(), EventEnvelope.RecipientScope.OWNER, null, null);
        var facts = new OrderPolicy.Facts(id, actor.id(), OrderStatus.PENDING_PAYMENT,
                null, saved.version());
        return new UpdatedOrder(id, numbers.committedNumber(saved.numberValue()),
                money(totals.netAmount()), money(totals.vatAmount()),
                money(totals.grossTotal()), new UtcTimestamp(saved.updatedAt()),
                saved.version(), policy.availableActions(actor, facts).stream()
                        .map(ActionHint::from).toList());
    }

    public CommandResult create(OrderCreateRequestDto request, String idempotencyKey) {
        if (request == null || request.items() == null || request.items().isEmpty()
                || request.items().size() > 100 || request.pricingMode() == null
                || request.discountPercent() == null) {
            throw BusinessRuleException.invalidInput("ORDER_INPUT_INVALID",
                    "أكمل بيانات الطلب وأضف بنداً واحداً إلى ١٠٠ بند.");
        }
        BuyerBilling buyer = BuyerBilling.normalize(request.billingType(),
                request.buyerVatNumber(), request.buyerAddress(), request.buyerIdType(),
                request.buyerIdNumber(), request.buyerStreet(), request.buyerBuildingNumber(),
                request.buyerDistrict(), request.buyerCity(), request.buyerPostalCode(),
                request.buyerCountryCode());
        String customerName = requiredCustomerName(request.customerName(), buyer.billingType());
        String phone = requiredCustomerPhone(request.customerPhone());
        String buyerVat = buyer.vatNumber();
        String buyerAddress = buyer.address();
        List<String> notes = new ArrayList<>(request.items().size());
        List<Map<String, Object>> hashedLines = new ArrayList<>(request.items().size());
        List<PricingModeResolver.LineSelection> selections = new ArrayList<>(request.items().size());
        for (OrderItemRequestDto item : request.items()) {
            if (item == null || item.catalogItemId() == null || item.catalogVersion() == null
                    || item.quantity() == null) {
                throw BusinessRuleException.invalidInput("ORDER_LINE_INVALID",
                        "مرجع المنتج ونسخته وكميته مطلوبة لكل بند.");
            }
            String note = optional(item.note());
            notes.add(note);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("catalogItemId", item.catalogItemId());
            line.put("catalogVersion", item.catalogVersion());
            line.put("quantity", item.quantity().value());
            line.put("unitPriceGross", item.unitPriceGross() == null
                    ? null : item.unitPriceGross().value());
            line.put("note", note);
            line.put("configuration", configurationHash(item.configuration()));
            hashedLines.add(line);
            selections.add(new PricingModeResolver.LineSelection(item.catalogItemId(), null,
                    item.catalogVersion(), item.quantity().value(),
                    item.unitPriceGross() == null ? null : item.unitPriceGross().value(),
                    false, item.configuration()));
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        normalized.put("customerName", customerName);
        normalized.put("customerPhone", phone);
        normalized.put("buyerVatNumber", buyerVat);
        normalized.put("buyerAddress", buyerAddress);
        normalized.put("billingType", buyer.billingType());
        normalized.put("buyerIdType", buyer.idType());
        normalized.put("buyerIdNumber", buyer.idNumber());
        normalized.put("buyerStreet", buyer.street());
        normalized.put("buyerBuildingNumber", buyer.buildingNumber());
        normalized.put("buyerDistrict", buyer.district());
        normalized.put("buyerCity", buyer.city());
        normalized.put("buyerPostalCode", buyer.postalCode());
        normalized.put("buyerCountryCode", buyer.countryCode());
        normalized.put("pricingMode", request.pricingMode());
        normalized.put("discountPercent", request.discountPercent());
        normalized.put("items", hashedLines);
        return commands.execute(CommandOperation.ORDERS_CREATE, idempotencyKey, null,
                normalized, actor -> authorization.requireGrant(actor, "orders.create"), () -> {
                    PricingMode mode;
                    try { mode = PricingMode.valueOf(request.pricingMode()); }
                    catch (IllegalArgumentException invalid) {
                        throw BusinessRuleException.invalidInput("PRICING_MODE_INVALID",
                                "طريقة التسعير غير صالحة.");
                    }
                    PricingModeResolver.Preview calculated = pricing.forNewOrder(mode,
                            request.discountPercent(), selections);
                    var actor = authorization.currentActor();
                    long number = numbers.allocateForNewOrder();
                    UUID id = UUID.randomUUID();
                    PricedOrder totals = calculated.totals();
                    OrderRepository.Created saved = orders.insert(id, number, actor.id(),
                            customerName, phone, buyer, totals);
                    orders.insertLines(id, totals.lines(), calculated.snapshots(), notes);
                    catalogUsage.recordCreatedOrder(id);
                    events.write(DomainEventWriter.Type.ORDER_CREATED, id, saved.version(),
                            actor.id(), EventEnvelope.RecipientScope.OWNER, null, null);
                    List<Line> responseLines = new ArrayList<>(totals.lines().size());
                    for (int index = 0; index < totals.lines().size(); index++) {
                        PricedLine line = totals.lines().get(index);
                        var snapshot = calculated.snapshots().get(index);
                        responseLines.add(new Line(line.position(), line.catalogItemId(),
                                snapshot.catalogVersion(), snapshot.categoryCode(),
                                snapshot.categoryNameAr(), snapshot.kind().name(),
                                snapshot.nameAr(), snapshot.unit(), money(line.catalogUnitGross()),
                                money(line.appliedUnitGross()), new QuantityAmount(line.quantity()),
                                notes.get(index), line.vatRatePercent(),
                                money(line.grossBeforeDiscount()), money(line.discountAmount()),
                                money(line.netAmount()), money(line.vatAmount()),
                                money(line.grossAfterDiscount())));
                    }
                    var facts = new OrderPolicy.Facts(id, actor.id(),
                            OrderStatus.PENDING_PAYMENT, null, saved.version());
                    CreatedOrder response = new CreatedOrder(id, numbers.committedNumber(number),
                            actor.id(), customerName, phone, buyerVat, buyerAddress,
                            OrderStatus.PENDING_PAYMENT.name(), mode.name(), totals.discountPercent(),
                            responseLines, money(totals.totalBeforeDiscount()),
                            money(totals.discountAmount()), money(totals.netAmount()),
                            money(totals.vatAmount()), money(totals.grossTotal()),
                            new UtcTimestamp(saved.createdAt()), new UtcTimestamp(saved.updatedAt()),
                            saved.version(), policy.availableActions(actor, facts).stream()
                                    .map(ActionHint::from).toList());
                    return new CommandResult(201, id, "/api/v1/orders/" + id,
                            json.writeValueAsString(response));
                });
    }

    private static String requiredCustomerName(String value, String billingType) {
        String name = optional(value);
        if (name == null) {
            throw BusinessRuleException.invalidInput("BUYER_NAME_REQUIRED",
                    "COMPANY".equals(billingType) ? "اسم الشركة القانوني مطلوب." : "اسم العميل مطلوب.");
        }
        return name;
    }

    private static String requiredCustomerPhone(String value) {
        if (value == null || value.isBlank()) {
            throw BusinessRuleException.invalidInput("CUSTOMER_PHONE_REQUIRED", "رقم جوال العميل مطلوب.");
        }
        if (!PhoneNormalizer.isValid(value)) {
            throw BusinessRuleException.invalidInput("CUSTOMER_PHONE_INVALID",
                    "رقم الجوال يجب أن يتكون من ١٠ أرقام ويبدأ بـ 05.");
        }
        return PhoneNormalizer.normalize(value);
    }

    private static String optional(String value) {
        if (value == null) return null;
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Map<String, Object> configurationHash(OrderLineConfiguration input) {
        if (input == null) return null;
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("itemCount", input.itemCount());
        values.put("lengthCm", input.lengthCm() == null
                ? null : input.lengthCm().value());
        values.put("widthCm", input.widthCm() == null
                ? null : input.widthCm().value());
        values.put("selectedOptionIds", input.selectedOptionIds());
        values.put("discountPercent", input.discountPercent());
        values.put("manualUnitGross", input.manualUnitGross() == null
                ? null : input.manualUnitGross().value());
        return values;
    }

    private static MoneyAmount money(java.math.BigDecimal value) { return new MoneyAmount(value); }
}
