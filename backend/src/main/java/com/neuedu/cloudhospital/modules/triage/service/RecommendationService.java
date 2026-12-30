package com.neuedu.cloudhospital.modules.triage.service;

import com.neuedu.cloudhospital.shared.api.DoctorQueryApi;
import com.neuedu.cloudhospital.shared.dto.DepartmentDTO;
import com.neuedu.cloudhospital.shared.dto.DoctorDTO;
import com.neuedu.cloudhospital.shared.dto.ScheduleDTO;
import com.neuedu.cloudhospital.modules.triage.service.InterviewService.Failure;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("mysql")
public class RecommendationService {
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record DepartmentMatch(DepartmentDTO department, String reason, ScheduleDTO nextSchedule) {}
    public record DoctorMatch(DoctorDTO doctor, ScheduleDTO schedule, String reason) {}

    private final InterviewService interviews;
    private final DoctorQueryApi directory;
    private final DeepSeekInterview ai;

    public RecommendationService(InterviewService interviews, DoctorQueryApi directory, DeepSeekInterview ai) {
        this.interviews = interviews;
        this.directory = directory;
        this.ai = ai;
    }

    public List<DepartmentMatch> departments(long id) {
        return recommend(interviews.summary(id), directory, ai);
    }

    static List<DepartmentMatch> recommend(com.neuedu.cloudhospital.shared.dto.TriageSummaryDTO summary,
                                           DoctorQueryApi directory, DeepSeekInterview ai) {
        var symptoms = summary.symptoms();
        if (symptoms.isEmpty() || TriageSafety.urgent(String.join("，", symptoms))) return List.of();
        var departments = directory.listDepartments();
        var saved = departments.stream().filter(d -> d.departmentId().equals(summary.recommendedDepartmentId()))
                .findFirst();
        Map<String, String> catalog = new LinkedHashMap<>();
        for (var dept : departments) catalog.put(dept.name(), dept.description());
        var primary = saved.or(() -> Optional.ofNullable(ai).flatMap(model -> model.department(symptoms, catalog))
                .flatMap(name -> departments.stream().filter(d -> name.equals(d.name())).findFirst()));
        if (primary.isEmpty()) return List.of();
        var first = primary.get();
        var today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        var result = new ArrayList<DepartmentMatch>();
        result.add(new DepartmentMatch(first, "根据导诊摘要：" + String.join("、", symptoms),
                nearest(directory, first, today)));
        departments.stream().filter(d -> !first.departmentId().equals(d.departmentId()))
                .map(d -> alternative(first.name(), d, symptoms, directory, today))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing((DepartmentMatch m) -> m.nextSchedule().visitDate())
                        .thenComparing(m -> m.nextSchedule().timeSlot())
                        .thenComparing(m -> m.nextSchedule().remainingQuota(), Comparator.reverseOrder()))
                .limit(2).forEachOrdered(result::add);
        return result;
    }

    // Only consider related outpatient services with explicit positive symptom evidence.
    private static DepartmentMatch alternative(String primary, DepartmentDTO dept, List<String> symptoms,
                                                DoctorQueryApi directory, LocalDate today) {
        if (!Set.of("呼吸内科", "耳鼻喉科", "全科门诊", "消化内科", "神经内科").contains(primary)) return null;
        String pattern = switch (dept.name()) {
            case "耳鼻喉科" -> "鼻塞|流鼻涕|流涕|咽痛|嗓子疼|耳鸣";
            case "呼吸内科" -> "咳嗽|咳痰";
            case "消化内科" -> "反酸|烧心|腹胀|便秘";
            case "神经内科" -> "失眠|头晕";
            case "全科门诊" -> "咳嗽|鼻塞|流鼻涕|咽痛|嗓子疼|乏力|发热|反酸|腹胀|失眠|头晕";
            default -> null;
        };
        if (pattern == null) return null;
        var evidence = symptoms.stream().filter(s -> s.matches("(?:昨天开始|今天开始|最近|一直|有点)?(" + pattern + ")"))
                .findFirst();
        if (evidence.isEmpty()) return null;
        var slot = nearest(directory, dept, today);
        return slot == null ? null : new DepartmentMatch(dept,
                "您提到“" + evidence.get() + "”，可以到" + dept.name() + "咨询这一症状。", slot);
    }

    private static ScheduleDTO nearest(DoctorQueryApi directory, DepartmentDTO dept, LocalDate today) {
        for (int i = 0; i <= 7; i++) {
            var slot = available(directory, dept.departmentId(), today.plusDays(i), List.of()).stream()
                    .map(DoctorMatch::schedule)
                    .min(Comparator.comparing(ScheduleDTO::timeSlot)
                            .thenComparing(ScheduleDTO::remainingQuota, Comparator.reverseOrder()));
            if (slot.isPresent()) return slot.get();
        }
        return null;
    }

    public List<DoctorMatch> doctors(long id, long department, LocalDate date) {
        var summary = interviews.summary(id);
        if (department <= 0 || date == null) throw new Failure(400, 10001, "请选择科室和日期");
        if (date.isBefore(LocalDate.now(ZoneId.of("Asia/Shanghai")))) return List.of();
        return available(directory, department, date, summary.symptoms());
    }

    static List<DoctorMatch> available(DoctorQueryApi directory, long department, LocalDate date,
                                       List<String> symptoms) {
        var result = new ArrayList<DoctorMatch>();
        Map<Long, DoctorDTO> doctors = new HashMap<>();
        for (var slot : directory.listSchedules(department, date)) {
            if (!date.equals(slot.visitDate()) || !Objects.equals(department, slot.departmentId())
                    || slot.remainingQuota() == null || slot.remainingQuota() <= 0) continue;
            var doctor = doctors.computeIfAbsent(slot.doctorId(), directory::getDoctor);
            if (doctor == null || !Objects.equals(doctor.doctorId(), slot.doctorId())
                    || !Objects.equals(doctor.departmentId(), department)) continue;
            String reason = "所选日期有号，擅长：" + doctor.specialty();
            result.add(new DoctorMatch(doctor, slot, reason));
        }
        result.sort(Comparator.comparing((DoctorMatch m) -> symptoms.stream()
                .noneMatch(m.doctor().specialty()::contains))
                .thenComparing(m -> m.schedule().timeSlot())
                .thenComparing(m -> m.schedule().scheduleId()));
        return result;
    }
}
