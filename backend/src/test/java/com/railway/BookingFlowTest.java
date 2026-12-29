package com.railway;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.railway.common.*;
import com.railway.controller.*;
import com.railway.service.BookingService;
import com.railway.service.OrderService;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringJUnitWebConfig(BookingFlowTest.Config.class)
@TestPropertySource(properties = {"railway.jwt.secret=railpass-local-test-only-0123456789", "railway.jwt.expiration=60000"})
class BookingFlowTest {
    // Only the tested MVC and persistence components, no application bootstrap, server or file database.
    @Configuration
    @EnableWebMvc
    @EnableTransactionManagement
    @MapperScan("com.railway.mapper")
    @Import({BookingService.class, OrderService.class, TicketController.class, OrderController.class,
            PassengerController.class, PayController.class, AuthInterceptor.class, WebConfig.class,
            MybatisPlusConfig.class, JwtUtil.class, GlobalExceptionHandler.class})
    static class Config {
        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource("jdbc:h2:mem:booking;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        }

        @Bean
        SqlSessionFactory sessionFactory(DataSource db, MybatisPlusConfig config) throws Exception {
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(db);
            factory.setPlugins(config.mybatisPlusInterceptor());
            return factory.getObject();
        }

        @Bean
        DataSourceTransactionManager transactions(DataSource db) {
            return new DataSourceTransactionManager(db);
        }
    }

    private static final String TICKETS = "/api/ticket-service/ticket/";
    private static final String ORDERS = "/api/order-service/order/ticket/";
    private static final String PAY = "/api/pay-service/pay/";
    private static final String PASSENGERS = "/api/user-service/passenger/";
    private final ObjectMapper json = new ObjectMapper();
    private final LocalDate date = LocalDate.now().plusDays(1);
    private final ResourceDatabasePopulator scripts = new ResourceDatabasePopulator(
            new ClassPathResource("schema.sql"), new ClassPathResource("data.sql"));
    @Autowired WebApplicationContext context;
    @Autowired DataSource db;
    @Autowired JwtUtil jwt;
    private MockMvc mvc;
    private JdbcTemplate sql;
    private String alice;
    private String bob;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        sql = new JdbcTemplate(db);
        sql.execute("DROP ALL OBJECTS");
        scripts.setSqlScriptEncoding("UTF-8");
        scripts.execute(db);
        sql.update("""
                INSERT INTO t_passenger (id, username, real_name, id_type, id_card) VALUES
                (1,'alice','甲',0,'A1'),(2,'alice','乙',0,'A2'),(3,'bob','丙',0,'B1')
                """);
        alice = jwt.generateToken(2L, "alice");
        bob = "Bearer " + jwt.generateToken(3L, "bob");
    }

    @Test
    void purchasePayRetryAndRefundRespectFareDateAndOverlappingRoutes() throws Exception {
        assertThat(remaining(date, "HZH", 2)).isEqualTo(450);
        var request = booking(1, 2);
        String sn = orderSn(call(request, alice));
        assertThat(remaining(date, "HZH", 2)).isEqualTo(448);
        assertThat(remaining(date, "JNK", 2)).isEqualTo(448);
        assertThat(remaining(date.plusDays(1), "HZH", 2)).isEqualTo(450);
        assertThat(sql.queryForObject("SELECT riding_date FROM t_order", LocalDate.class)).isEqualTo(date);
        JsonNode details = call(get(ORDERS + "query").param("orderSn", sn), alice).at("/data/passengerDetails");
        assertThat(details.size()).isEqualTo(2);
        assertThat(details.get(0).get("seatNumber")).isNotEqualTo(details.get(1).get("seatNumber"));
        assertThat(details.get(0).get("amount").asInt()).isEqualTo(53850);
        assertThat(call(get(ORDERS + "self/page"), alice).at("/data/records/0/orderSn").asText()).isEqualTo(sn);
        assertThat(success(call(booking(1), alice))).isFalse();
        assertThat(success(call(body(TICKETS + "refund", Map.of("orderSn", sn)), alice))).isFalse();
        assertThat(success(call(body(PAY + "create", Map.of("orderSn", sn, "totalAmount", 1)), alice))).isFalse();
        assertState(0, 2);
        var paid = race(() -> pay(sn), () -> pay(sn));
        assertThat(paid).allMatch(this::success);
        assertThat(paid.get(0).at("/data/paySn")).isEqualTo(paid.get(1).at("/data/paySn"));
        assertThat(sql.queryForObject("SELECT total_amount FROM t_pay", Integer.class)).isEqualTo(107700);
        assertState(10, 2);
        assertThat(remaining(date, "HZH", 2)).isEqualTo(448);
        assertThat(success(call(body(TICKETS + "cancel", Map.of("orderSn", sn)), alice))).isFalse();
        assertThat(success(call(body(TICKETS + "refund", Map.of("orderSn", sn)), alice))).isTrue();
        assertState(40, 2);
        assertThat(call(get(PAY + "query/order-sn").param("orderSn", sn), alice).at("/data/status").asInt()).isEqualTo(2);
        assertThat(success(pay(sn))).isFalse();
        assertThat(success(call(body(TICKETS + "refund", Map.of("orderSn", sn)), alice))).isFalse();
        assertThat(remaining(date, "HZH", 2)).isEqualTo(450);
    }

    @Test
    void missingAuthenticationAndOtherAccountsCannotUseOrderOrPassengerData() throws Exception {
        String sn = orderSn(call(booking(1), alice));
        assertThat(success(call(get(ORDERS + "self/page"), ""))).isFalse();
        assertThat(success(call(booking(2), "invalid"))).isFalse();
        JsonNode page = call(get(ORDERS + "page").param("userId", "2"), bob);
        assertThat(success(page)).isTrue();
        assertThat(page.at("/data/total").asInt()).isZero();
        assertThat(success(call(get(ORDERS + "query").param("orderSn", sn), bob))).isFalse();
        assertThat(success(call(get(PAY + "query/order-sn").param("orderSn", sn), bob))).isFalse();
        assertThat(success(call(body(PAY + "create", Map.of("orderSn", sn)), bob))).isFalse();
        assertThat(success(call(body(TICKETS + "cancel", Map.of("orderSn", sn)), bob))).isFalse();
        assertThat(success(call(body(PASSENGERS + "remove", Map.of("id", 2)), bob))).isFalse();
        assertThat(call(get(PASSENGERS + "query").param("username", "alice"), bob).at("/data/0/id").asInt()).isEqualTo(3);
        assertState(0, 1);
    }

    @Test
    void bookingUsesSavedPassengerAndRejectsInvalidJourneys() throws Exception {
        var passenger = Map.of("username", "bob", "realName", "丁", "idCard", "A3", "idType", 0);
        assertThat(success(call(body(PASSENGERS + "save", passenger), alice))).isTrue();
        int id = sql.queryForObject("SELECT id FROM t_passenger WHERE username='alice' AND id_card='A3'", Integer.class);
        var update = Map.of("id", id, "realName", "戊", "idCard", "A3", "idType", 0);
        assertThat(success(call(body(PASSENGERS + "update", update), bob))).isFalse();
        assertThat(success(call(body(PASSENGERS + "update", update), alice))).isTrue();
        assertThat(success(call(body(TICKETS + "purchase/v2", Map.of("trainId", "1", "departure", "北京南",
                "arrival", "上海虹桥", "departureDate", date.toString(),
                "passengers", List.of(Map.of("passengerId", id, "seatType", 2)))), alice))).isFalse();
        sql.update("UPDATE t_train SET sale_status=1 WHERE id=1");
        assertThat(remaining(date, "HZH", 2)).isZero();
        assertThat(success(call(booking(id), alice))).isFalse();
        sql.update("UPDATE t_train SET sale_status=0 WHERE id=1");
        assertThat(success(call(booking(id), alice))).isTrue();
        assertThat(sql.queryForObject("SELECT real_name FROM t_order_item", String.class)).isEqualTo("戊");
    }

    @Test
    void failedMultiPassengerOrderRollsBackAndCancellationReleasesSeat() throws Exception {
        assertThat(success(call(booking(1, 3), alice))).isFalse();
        assertThat(success(call(booking(1, 1), alice))).isFalse();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM t_order", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM t_order_item", Integer.class)).isZero();
        String sn = orderSn(call(booking(1), alice));
        assertThat(success(call(body(TICKETS + "cancel", Map.of("orderSn", sn)), alice))).isTrue();
        assertState(60, 1);
        assertThat(success(pay(sn))).isFalse();
        assertThat(success(call(body(TICKETS + "cancel", Map.of("orderSn", sn)), alice))).isFalse();
        assertThat(remaining(date, "HZH", 2)).isEqualTo(450);
        assertThat(success(call(booking(1), alice))).isTrue();
    }

    @Test
    void lastSeatAndPaymentCancellationRaceEachHaveOneWinner() throws Exception {
        sql.update("UPDATE t_carriage SET seat_count = CASE WHEN carriage_number='04' THEN 1 ELSE 0 END WHERE train_id=1 AND carriage_type=2");
        var bookings = race(() -> call(booking(1), alice), () -> call(booking(2), alice));
        assertThat(bookings.stream().filter(this::success)).hasSize(1);
        assertState(0, 1);
        assertThat(remaining(date, "HZH", 2)).isZero();
        String sn = orderSn(bookings.stream().filter(this::success).findFirst().orElseThrow());
        var results = race(() -> pay(sn), () -> call(body(TICKETS + "cancel", Map.of("orderSn", sn)), alice));
        assertThat(results.stream().filter(this::success)).hasSize(1);
        boolean paid = success(results.get(0));
        assertState(paid ? 10 : 60, 1);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM t_pay", Integer.class)).isEqualTo(paid ? 1 : 0);
        assertThat(remaining(date, "HZH", 2)).isEqualTo(paid ? 0 : 1);
    }

    @Test
    void initializationPreservesExistingOrdersAndSeedData() throws Exception {
        String sn = orderSn(call(booking(1), alice));
        sql.update("UPDATE t_user SET password='updated' WHERE username='admin'");
        scripts.execute(db);
        assertThat(sql.queryForObject("SELECT password FROM t_user WHERE username='admin'", String.class)).isEqualTo("updated");
        assertThat(call(get(ORDERS + "query").param("orderSn", sn), alice).at("/data/order/orderSn").asText()).isEqualTo(sn);
        assertThat(remaining(date, "HZH", 2)).isEqualTo(449);
        assertThat(remaining(date, "JNK", 2)).isEqualTo(449);
        assertThat(remaining(date.minusDays(2), "HZH", 2)).isZero();
    }

    private List<JsonNode> race(Callable<JsonNode> first, Callable<JsonNode> second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier start = new CyclicBarrier(2);
        try {
            Future<JsonNode> a = pool.submit(() -> { start.await(5, TimeUnit.SECONDS); return first.call(); });
            Future<JsonNode> b = pool.submit(() -> { start.await(5, TimeUnit.SECONDS); return second.call(); });
            return List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    private void assertState(int status, int passengers) {
        assertThat(sql.queryForList("SELECT status FROM t_order", Integer.class)).containsExactly(status);
        assertThat(sql.queryForList("SELECT status FROM t_order_item", Integer.class)).hasSize(passengers).containsOnly(status);
    }

    private int remaining(LocalDate day, String destination, int type) throws Exception {
        JsonNode seats = call(get(TICKETS + "query").param("fromStation", "BJP").param("toStation", destination)
                .param("departureDate", day.toString()), "").at("/data/trainList/0/seatClassList");
        for (JsonNode seat : seats) {
            if (seat.get("type").asInt() == type) {
                return seat.get("quantity").asInt();
            }
        }
        throw new AssertionError("Missing seat type " + type + " in " + seats);
    }

    private MockHttpServletRequestBuilder booking(Integer... ids) throws Exception {
        var passengers = List.of(ids).stream().map(id -> Map.of("passengerId", id, "seatType", 2)).toList();
        return body(TICKETS + "purchase/v2", Map.of("trainId", "1", "departure", "北京南",
                "arrival", "杭州东", "departureDate", date.toString(), "passengers", passengers));
    }

    private JsonNode pay(String sn) throws Exception {
        return call(body(PAY + "create", Map.of("orderSn", sn, "channel", 1)), alice);
    }

    private String orderSn(JsonNode response) {
        assertThat(success(response)).as(response.toString()).isTrue();
        return response.at("/data/orderSn").asText();
    }

    private boolean success(JsonNode response) {
        return response.get("success").asBoolean();
    }

    private MockHttpServletRequestBuilder body(String url, Object value) throws Exception {
        return post(url).contentType("application/json").content(json.writeValueAsBytes(value));
    }

    private JsonNode call(MockHttpServletRequestBuilder request, String token) throws Exception {
        var response = mvc.perform(request.header("Authorization", token)).andReturn().getResponse();
        JsonNode result = json.readTree(response.getContentAsByteArray());
        assertThat(result.get("message").asText()).doesNotContain("系统内部错误");
        return result;
    }
}
