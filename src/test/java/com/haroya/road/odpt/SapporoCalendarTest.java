package com.haroya.road.odpt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;

class SapporoCalendarTest {
  private static final String OPERATOR = "SapporoMunicipal";
  private static final String LINE = "14e57b4c05";
  private static final String STATION = "s000251";
  private static final FeedPolicy POLICY =
      new FeedPolicy(false, Instant.parse("2027-03-12T15:00:00Z"));
  private final EntityManager em = mock(EntityManager.class);

  @SuppressWarnings("unchecked")
  private final TypedQuery<Object[]> query = mock(TypedQuery.class, RETURNS_SELF);

  private final ObjectMapper mapper = new ObjectMapper();

  @ParameterizedTest
  @CsvSource({
    "2026-12-29T02:59:59+09:00,2026-12-28,Weekday",
    "2026-12-29T03:00:00+09:00,2026-12-29,SaturdayHoliday",
    "2026-12-30T03:00:00+09:00,2026-12-30,SaturdayHoliday",
    "2027-01-04T02:59:59+09:00,2027-01-03,SaturdayHoliday",
    "2027-01-04T03:00:00+09:00,2027-01-04,Weekday",
    "2027-12-29T03:00:00+09:00,2027-12-29,Weekday"
  })
  void stationInfoUsesTheTokyoServiceDay(String instant, String date, String calendar) {
    var clock = Clock.fixed(Instant.parse(instant), ServiceDay.TOKYO);
    var service = ServiceDay.at(clock.instant());
    var run = new StationRun();
    run.operatorId = OPERATOR;
    var rows = new ArrayList<Object[]>();
    rows.add(new Object[] {table(OPERATOR, LINE, calendar), run});
    if (date.equals("2026-12-29")) rows.add(new Object[] {table(OPERATOR, LINE, "Weekday"), run});
    when(em.createQuery(anyString(), eq(Object[].class))).thenReturn(query);
    when(query.getResultList()).thenReturn(rows);
    var response = new StationInfoController(em, clock, mapper, POLICY).info(STATION).getBody();
    assertThat(response.serviceDate()).isEqualTo(LocalDate.parse(date));
    assertThat(response.calendar()).isEqualTo(calendar);
    assertThat(response.specialScheduleUnverified()).isFalse();
    assertThat(response.timetables())
        .singleElement()
        .satisfies(
            board ->
                assertThat(board.first().time())
                    .isEqualTo(calendar.equals("Weekday") ? "06:00" : "07:00"));
    verify(query).setParameter("day", service.calendar());
    verify(query)
        .setParameter("separate", date.equals("2026-12-29") ? calendar : service.separate());
  }

  @ParameterizedTest
  @CsvSource({"s000233,14e57b4c05", "s000233,5fb0195a0d", "s000233,ce2dc45024"})
  void explicitDatesUseTheRequestedSubwayLine(String station, String line) {
    var clock = Clock.fixed(Instant.parse("2026-12-28T03:00:00Z"), ServiceDay.TOKYO);
    var date = LocalDate.of(2026, 12, 29);
    when(em.createQuery(anyString(), eq(Object[].class))).thenReturn(query);
    when(query.getResultList())
        .thenReturn(
            List.of(
                new Object[] {table(OPERATOR, line, "Weekday").payload, null, OPERATOR, "Weekday"},
                new Object[] {
                  table(OPERATOR, line, "SaturdayHoliday").payload,
                  null,
                  OPERATOR,
                  "SaturdayHoliday"
                }));
    var response =
        new StationTimetableController(em, clock, mapper, POLICY)
            .day(station, line, date)
            .getBody();
    assertThat(response.serviceDate()).isEqualTo(date);
    assertThat(response.calendar()).isEqualTo("SaturdayHoliday");
    assertThat(response.specialScheduleUnverified()).isFalse();
    assertThat(response.timetables())
        .singleElement()
        .satisfies(board -> assertThat(board.departures().getFirst().time()).isEqualTo("07:00"));
    verify(query).setParameter("day", "Weekday");
    verify(query).setParameter("separate", "SaturdayHoliday");
  }

  @Test
  void everySubwayStopUsesOnlyTheHolidayBoardForAllSixServiceDays() throws IOException {
    var source =
        new ClassPathResource("flag-stations.tsv").getContentAsString(StandardCharsets.UTF_8);
    var lines = Set.of(LINE, "5fb0195a0d", "ce2dc45024");
    int count = 0;
    for (String row : source.lines().filter(s -> !s.startsWith("#")).toList()) {
      var fields = row.split("\t", -1);
      for (String line : fields[4].split(",", -1)) {
        if (!lines.contains(line)) continue;
        count++;
        for (int i = 0; i < 6; i++) {
          var date = LocalDate.of(2026, 12, 29).plusDays(i);
          var calendar = new StationCalendar(ServiceDay.on(date), fields[0]);
          assertThat(calendar.accepts(OPERATOR, line, "Weekday")).isFalse();
          assertThat(calendar.accepts(OPERATOR, line, "SaturdayHoliday")).isTrue();
          assertThat(calendar.summary().calendar()).isEqualTo("SaturdayHoliday");
          assertThat(calendar.summary().unverified()).isFalse();
        }
      }
    }
    assertThat(count).isEqualTo(49);
  }

  @Test
  void theSusukinoTramKeepsItsOwnCalendar() {
    var service = ServiceDay.on(LocalDate.of(2026, 12, 29));
    var calendar = new StationCalendar(service, STATION);
    assertThat(calendar.accepts(OPERATOR, LINE, "SaturdayHoliday")).isTrue();
    assertThat(calendar.accepts("Tram", "20116e7ecf", "SaturdayHoliday")).isFalse();
    assertThat(calendar.accepts("Tram", "20116e7ecf", "Weekday")).isTrue();
    assertThat(calendar.accepts(OPERATOR, "20116e7ecf", "SaturdayHoliday")).isFalse();
    assertThat(calendar.accepts("Other", LINE, "SaturdayHoliday")).isFalse();
    assertThat(calendar.summary()).isEqualTo(service);
    assertThat(new StationCalendar(service, "s004387").separate()).isEqualTo("Weekday");
  }

  @Test
  void theOtherNewYearCalendarsRemainUnverified() {
    var service = ServiceDay.on(LocalDate.of(2026, 12, 30));
    var calendar = new StationCalendar(service, STATION);
    assertThat(calendar.accepts("Tram", "20116e7ecf", "Holiday")).isTrue();
    assertThat(calendar.summary().unverified()).isTrue();
    var nextYear = ServiceDay.on(LocalDate.of(2027, 12, 30));
    var later = new StationCalendar(nextYear, STATION);
    assertThat(later.accepts(OPERATOR, LINE, "SaturdayHoliday")).isTrue();
    assertThat(later.summary().unverified()).isTrue();
  }

  private StationData table(String operator, String line, String day) {
    var row = new StationData();
    row.operatorId = operator;
    row.serviceDay = day;
    row.payload =
        """
        {"operator":"%s","line":"%s","railway":"Railway","direction":"Test",
         "source":{"credit":"Sapporo","terms":"test"},
         "departures":[{"time":"%s","dayOffset":0,"destinations":[]}]}
        """
            .formatted(operator, line, day.equals("Weekday") ? "06:00" : "07:00");
    return row;
  }
}
