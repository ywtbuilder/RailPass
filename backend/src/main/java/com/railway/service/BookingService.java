package com.railway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.railway.common.BizException;
import com.railway.entity.*;
import com.railway.mapper.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class BookingService {
    private final TrainMapper trainMapper;
    private final TrainStationRelationMapper relationMapper;
    private final TrainStationPriceMapper priceMapper;
    private final CarriageMapper carriageMapper;
    private final PassengerMapper passengerMapper;
    private final OrderMapper orderMapper;
    private final OrderItemMapper itemMapper;

    public record PassengerSeat(@JsonAlias("id") Long passengerId, Integer seatType) {}
    public record PurchaseRequest(Long trainId, String departure, String arrival,
                                  @JsonAlias("ridingDate") LocalDate departureDate,
                                  List<PassengerSeat> passengers, Integer chooseType) {}

    private record SeatNumber(String carriage, String number) {}

    // The sample timetable repeats daily. The original timestamps supply the duration, including overnight trips.
    public static class Availability {
        private final Map<Integer, Deque<SeatNumber>> seats = new HashMap<>();
        private final Set<String> documents = new HashSet<>();
        private final LocalDateTime departure;
        private final LocalDateTime arrival;
        private final boolean onSale;

        private Availability(Train train, TrainStationRelation route, LocalDate date) {
            departure = date.atTime(route.getDepartureTime().toLocalTime());
            Duration duration = Duration.between(route.getDepartureTime(), route.getArrivalTime());
            arrival = departure.plus(duration);
            onSale = Objects.equals(train.getSaleStatus(), 0) && departure.isAfter(LocalDateTime.now())
                    && arrival.isAfter(departure);
        }

        public boolean onSale() {
            return onSale;
        }

        public int remaining(Integer type) {
            return seats.containsKey(type) ? seats.get(type).size() : 0;
        }

        private SeatNumber reserve(Integer type, Passenger passenger) {
            if (!documents.add(document(passenger.getIdType(), passenger.getIdCard()))) {
                throw new BizException("同一乘车人不能重复购买该区间的车票");
            }
            if (remaining(type) == 0) {
                throw new BizException("余票不足，请重新查询");
            }
            return seats.get(type).removeFirst();
        }
    }

    private static String document(Integer type, String number) {
        return type + ":" + number.trim().toUpperCase(Locale.ROOT);
    }

    public Availability availability(Train train, TrainStationRelation route, LocalDate date) {
        Availability result = new Availability(train, route, date);
        if (!result.onSale()) {
            return result;
        }
        Set<SeatNumber> occupied = new HashSet<>();
        for (OrderItem item : itemMapper.occupiedSeats(train.getId(), result.departure, result.arrival)) {
            occupied.add(new SeatNumber(item.getCarriageNumber(), item.getSeatNumber()));
            if (item.getIdCard() != null) {
                result.documents.add(document(item.getIdType(), item.getIdCard()));
            }
        }
        List<Carriage> carriages = carriageMapper.selectList(new LambdaQueryWrapper<Carriage>()
                .eq(Carriage::getTrainId, train.getId()).orderByAsc(Carriage::getCarriageNumber));
        for (Carriage carriage : carriages) {
            Deque<SeatNumber> free = result.seats.computeIfAbsent(carriage.getCarriageType(), k -> new ArrayDeque<>());
            for (int i = 1; i <= carriage.getSeatCount(); i++) {
                SeatNumber seat = new SeatNumber(carriage.getCarriageNumber(), String.valueOf(i));
                if (!occupied.contains(seat)) {
                    free.add(seat);
                }
            }
        }
        return result;
    }

    @Transactional
    public String purchase(PurchaseRequest req, Long userId, String username) {
        if (req.passengers() == null || req.passengers().isEmpty()) {
            throw new BizException("请选择乘车人");
        }
        // All buyers of this train lock the same row before reading the occupied seats.
        Train train = trainMapper.selectOne(new LambdaQueryWrapper<Train>()
                .eq(Train::getId, req.trainId()).last("FOR UPDATE"));
        if (train == null) {
            throw new BizException("车次不存在");
        }
        TrainStationRelation route = relationMapper.selectOne(new LambdaQueryWrapper<TrainStationRelation>()
                .eq(TrainStationRelation::getTrainId, train.getId())
                .eq(TrainStationRelation::getDeparture, req.departure())
                .eq(TrainStationRelation::getArrival, req.arrival()));
        if (route == null) {
            throw new BizException("该车次无此区间");
        }
        LocalDate date = req.departureDate() == null ? LocalDate.now() : req.departureDate();
        Availability available = availability(train, route, date);
        if (!available.onSale()) {
            throw new BizException("该车次已发车或停售");
        }

        Order order = new Order();
        order.setOrderSn("OR" + UUID.randomUUID());
        order.setUserId(userId);
        order.setUsername(username);
        order.setTrainId(train.getId());
        order.setTrainNumber(train.getTrainNumber());
        order.setDeparture(route.getDeparture());
        order.setArrival(route.getArrival());
        order.setRidingDate(date);
        order.setDepartureTime(available.departure);
        order.setArrivalTime(available.arrival);
        order.setOrderTime(LocalDateTime.now());
        order.setStatus(OrderService.PENDING);
        orderMapper.insert(order);

        for (PassengerSeat choice : req.passengers()) {
            if (choice == null || choice.passengerId() == null || choice.seatType() == null) {
                throw new BizException("请选择乘车人和席别");
            }
            Passenger passenger = passengerMapper.selectOne(new LambdaQueryWrapper<Passenger>()
                    .eq(Passenger::getId, choice.passengerId()).eq(Passenger::getUsername, username));
            if (passenger == null || passenger.getIdType() == null || passenger.getIdCard() == null
                    || passenger.getIdCard().isBlank() || passenger.getRealName() == null || passenger.getRealName().isBlank()) {
                throw new BizException("乘车人不存在或证件信息不完整");
            }
            TrainStationPrice price = priceMapper.selectOne(new LambdaQueryWrapper<TrainStationPrice>()
                    .eq(TrainStationPrice::getTrainId, train.getId())
                    .eq(TrainStationPrice::getDeparture, route.getDeparture())
                    .eq(TrainStationPrice::getArrival, route.getArrival())
                    .eq(TrainStationPrice::getSeatType, choice.seatType()));
            if (price == null || price.getPrice() == null || price.getPrice() <= 0) {
                throw new BizException("该区间无此席别的票价");
            }
            SeatNumber seat = available.reserve(choice.seatType(), passenger);
            OrderItem item = new OrderItem();
            item.setOrderSn(order.getOrderSn());
            item.setUserId(userId);
            item.setUsername(username);
            item.setTrainId(train.getId());
            item.setCarriageNumber(seat.carriage());
            item.setSeatNumber(seat.number());
            item.setSeatType(choice.seatType());
            item.setRealName(passenger.getRealName());
            item.setIdType(passenger.getIdType());
            item.setIdCard(passenger.getIdCard());
            item.setPhone(passenger.getPhone());
            item.setTicketType(passenger.getDiscountType());
            item.setAmount(price.getPrice());
            item.setStatus(OrderService.PENDING);
            itemMapper.insert(item);
        }
        return order.getOrderSn();
    }
}
