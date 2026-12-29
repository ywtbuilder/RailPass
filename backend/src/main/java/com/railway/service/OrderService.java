package com.railway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.railway.common.BizException;
import com.railway.entity.Order;
import com.railway.entity.OrderItem;
import com.railway.entity.Pay;
import com.railway.mapper.OrderItemMapper;
import com.railway.mapper.OrderMapper;
import com.railway.mapper.PayMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrderService {
    static final int PENDING = 0, PAID = 10, REFUNDED = 40, CANCELLED = 60;
    private static final int PAY_SUCCESS = 1, PAY_REFUNDED = 2;

    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final PayMapper payMapper;

    public record PayCreateRequest(String orderSn, Integer channel, Integer tradeType,
                                   String subject, Integer totalAmount) {}

    public Order findOrder(String orderSn, Long userId) {
        return findOrder(orderSn, userId, false);
    }

    private Order findOrder(String orderSn, Long userId, boolean lock) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderSn, orderSn).eq(Order::getUserId, userId)
                .last(lock, "FOR UPDATE"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        return order;
    }

    public List<OrderItem> items(Order order) {
        return orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderSn, order.getOrderSn()).orderByAsc(OrderItem::getId));
    }

    public Pay payment(Order order) {
        return payMapper.selectOne(new LambdaQueryWrapper<Pay>().eq(Pay::getOrderSn, order.getOrderSn()));
    }

    @Transactional
    public Pay pay(PayCreateRequest req, Long userId) {
        Order order = findOrder(req.orderSn(), userId, true);
        long total = items(order).stream().mapToLong(OrderItem::getAmount).sum();
        if (total <= 0 || total > Integer.MAX_VALUE || (req.totalAmount() != null && req.totalAmount() != total)) {
            throw new BizException("支付金额与订单不符");
        }
        if (order.getStatus() == PAID) {
            Pay previous = payment(order);
            if (previous == null || previous.getStatus() != PAY_SUCCESS) {
                throw new BizException("支付记录异常");
            }
            return previous;
        }
        if (order.getStatus() != PENDING || !order.getDepartureTime().isAfter(LocalDateTime.now())) {
            throw new BizException("当前订单不可支付");
        }

        // Demo payments settle immediately. The locked order also serializes retries and cancellations.
        Pay pay = new Pay();
        pay.setOrderSn(order.getOrderSn());
        pay.setPaySn("PAY" + UUID.randomUUID());
        pay.setChannel(req.channel());
        pay.setTradeType(req.tradeType());
        pay.setSubject(req.subject());
        pay.setTotalAmount((int) total);
        pay.setPayTime(LocalDateTime.now());
        pay.setStatus(PAY_SUCCESS);
        payMapper.insert(pay);
        order.setPayType(pay.getChannel());
        order.setPayTime(pay.getPayTime());
        transition(order, PAID);
        return pay;
    }

    @Transactional
    public void cancel(String orderSn, Long userId) {
        Order order = findOrder(orderSn, userId, true);
        if (order.getStatus() != PENDING) {
            throw new BizException("仅待支付订单可以取消");
        }
        transition(order, CANCELLED);
    }

    @Transactional
    public void refund(String orderSn, Long userId) {
        Order order = findOrder(orderSn, userId, true);
        if (order.getStatus() != PAID || !order.getDepartureTime().isAfter(LocalDateTime.now())) {
            throw new BizException("仅开车前的已支付订单可以退票");
        }
        int updated = payMapper.update(null, new LambdaUpdateWrapper<Pay>()
                .eq(Pay::getOrderSn, orderSn).eq(Pay::getStatus, PAY_SUCCESS)
                .set(Pay::getStatus, PAY_REFUNDED).set(Pay::getUpdateTime, LocalDateTime.now()));
        if (updated != 1) {
            throw new BizException("支付记录异常，无法退票");
        }
        transition(order, REFUNDED);
    }

    private void transition(Order order, int next) {
        order.setStatus(next);
        order.setUpdateTime(LocalDateTime.now());
        orderMapper.updateById(order);
        int updated = orderItemMapper.update(null, new LambdaUpdateWrapper<OrderItem>()
                .eq(OrderItem::getOrderSn, order.getOrderSn())
                .set(OrderItem::getStatus, next).set(OrderItem::getUpdateTime, order.getUpdateTime()));
        if (updated == 0) {
            throw new BizException("缺少订单明细");
        }
    }
}
