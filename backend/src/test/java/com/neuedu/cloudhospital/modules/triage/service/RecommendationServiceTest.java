package com.neuedu.cloudhospital.modules.triage.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.neuedu.cloudhospital.shared.api.DoctorQueryApi;
import com.neuedu.cloudhospital.shared.dto.*;
import com.neuedu.cloudhospital.shared.enums.VisitSlot;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecommendationServiceTest {
    private final InterviewService interviews = mock(InterviewService.class);
    private final DoctorQueryApi directory = mock(DoctorQueryApi.class);
    private final LocalDate date = LocalDate.now().plusDays(3);

    private RecommendationService service(String answer) {
        when(interviews.summary(1L)).thenReturn(new TriageSummaryDTO(null, "鼻塞", List.of("鼻塞"), "三天", null));
        when(directory.listDepartments()).thenReturn(List.of(new DepartmentDTO(3L, "D", "演示科", "教学")));
        return new RecommendationService(interviews, directory,
                new DeepSeekInterview(new ObjectMapper(), prompt -> answer));
    }

    @Test
    void keepsFullPrimaryAndOffersOnlyAvailableMatchesInTimeOrder() {
        var tomorrow = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(1);
        var summary = new TriageSummaryDTO(null, "咳嗽", List.of("咳嗽", "流鼻涕"), "三天", 3L);
        when(directory.listDepartments()).thenReturn(List.of(
                new DepartmentDTO(3L, "RESP", "呼吸内科", ""),
                new DepartmentDTO(4L, "GP", "全科门诊", ""),
                new DepartmentDTO(5L, "ENT", "耳鼻喉科", "")));
        for (long n = 3; n <= 5; n++) {
            var slot = new ScheduleDTO(n, n, n, tomorrow, VisitSlot.MORNING, (int) n - 3);
            when(directory.listSchedules(n, tomorrow)).thenReturn(List.of(slot));
            when(directory.getDoctor(n)).thenReturn(new DoctorDTO(n, "医生", n, "医师", "教学"));
        }
        var results = RecommendationService.recommend(summary, directory, null);
        assertEquals(List.of(3L, 5L, 4L), results.stream().map(m -> m.department().departmentId()).toList());
        assertNull(results.get(0).nextSchedule());
        assertTrue(ScheduleAssistant.isLookup("还有其他科室可以挂吗？"));
        var options = new java.util.ArrayList<BookingDialog.Option>();
        var tool = new ScheduleAssistant(directory, null, java.time.Clock.systemUTC());
        var full = tool.alternativeReply("换个科室", summary, null, options);
        assertTrue(full.startsWith("呼吸内科从今天起 8 天内暂未查到可约号源。"));
        assertTrue(full.contains("您还可以挂耳鼻喉科或全科门诊，目前有号。"));
        assertEquals("耳鼻喉科", options.get(0).department());
        when(directory.listSchedules(5L, tomorrow)).thenReturn(List.of());
        when(directory.listSchedules(3L, tomorrow)).thenReturn(List.of(
                new ScheduleDTO(3L, 3L, 3L, tomorrow, VisitSlot.AFTERNOON, 5)));
        options.clear();
        var reply = tool.alternativeReply("换科室", summary, null, options);
        assertTrue(reply.startsWith("呼吸内科仍有号，最近可约 " + tomorrow + "下午，该排班还剩 5 个号。"));
        assertTrue(reply.contains("全科门诊的可约时段更早"));
        assertEquals("全科门诊", options.get(0).department());
        assertEquals(2, RecommendationService.recommend(summary, directory, null).size());
    }

    @Test
    void changingDepartmentsDoesNotSilentlySwitchToGeneralPractice() {
        String question = "心血管内科没有号了，可以换科室吗";
        assertTrue(ScheduleAssistant.alternatives(question));
        assertTrue(ScheduleAssistant.isLookup("可以换科室吗"));
        when(directory.listDepartments()).thenReturn(List.of(
                new DepartmentDTO(302L, "CARD", "心血管内科", ""),
                new DepartmentDTO(301L, "GP", "全科门诊", "")));
        var tool = new ScheduleAssistant(directory, null, java.time.Clock.systemUTC());
        var options = new java.util.ArrayList<BookingDialog.Option>();
        var symptoms = List.of("胸口有点闷", "有点心慌");
        var summary = new TriageSummaryDTO(null, "胸闷", symptoms, "三天", 302L);
        var reply = tool.alternativeReply(question, summary, null, options);
        assertTrue(reply.startsWith("心血管内科"), reply);
        assertTrue(reply.contains("暂时无法推荐其他科室"));
        assertTrue(options.isEmpty());
        var different = new TriageSummaryDTO(null, "胸闷", symptoms, "三天", 301L);
        assertTrue(tool.alternativeReply(question, different, null, options).contains("还是按导诊摘要"));
        verify(directory, never()).listSchedules(eq(301L), any());
    }

    @Test
    void onlyReturnsKnownDepartments() {
        assertEquals(3L, service("{\"department\":\"演示科\"}").departments(1).get(0).department().departmentId());
        assertTrue(service("{\"department\":null}").departments(1).isEmpty());
        assertEquals(502, assertThrows(InterviewService.Failure.class,
                () -> service("{\"department\":\"虚构科\"}").departments(1)).status);
    }

    @Test
    void checksAuthorizationBeforeDirectory() {
        when(interviews.summary(2L)).thenThrow(new InterviewService.Failure(403, 20003, "拒绝"));
        var api = new RecommendationService(interviews, directory, null);
        assertThrows(InterviewService.Failure.class, () -> api.doctors(2, 3, date));
        assertThrows(InterviewService.Failure.class, () -> api.departments(2));
        verifyNoInteractions(directory);
    }

    @Test
    void filtersAndRefreshesQuota() {
        var api = service("");
        var available = new ScheduleDTO(4L, 5L, 3L, date, VisitSlot.MORNING, 1);
        var full = new ScheduleDTO(4L, 5L, 3L, date, VisitSlot.MORNING, 0);
        var unrelated = new ScheduleDTO(6L, 7L, 3L, date, VisitSlot.MORNING, 1);
        when(directory.listSchedules(3L, date)).thenReturn(List.of(available, unrelated)).thenReturn(List.of(full));
        when(directory.getDoctor(5L)).thenReturn(new DoctorDTO(5L, "甲", 3L, "医师", "教学"));
        when(directory.getDoctor(7L)).thenReturn(new DoctorDTO(7L, "乙", 9L, "医师", "教学"));
        var results = api.doctors(1, 3, date);
        assertEquals(1, results.size());
        assertEquals(available, results.get(0).schedule());
        assertTrue(api.doctors(1, 3, date).isEmpty());
    }
}
