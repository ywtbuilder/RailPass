package com.railway.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.railway.entity.OrderItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OrderItemMapper extends BaseMapper<OrderItem> {
    // A seat can be used again after the passenger alights, or on another day's service.
    @Select("""
            SELECT i.carriage_number, i.seat_number, i.id_type, i.id_card
            FROM t_order_item i JOIN t_order o ON i.order_sn = o.order_sn
            WHERE o.train_id = #{trainId} AND o.departure_time < #{arrival} AND o.arrival_time > #{departure}
              AND o.status IN (0, 10, 20, 30) AND o.del_flag = 0 AND i.del_flag = 0
            """)
    List<OrderItem> occupiedSeats(Long trainId, LocalDateTime departure, LocalDateTime arrival);
}
