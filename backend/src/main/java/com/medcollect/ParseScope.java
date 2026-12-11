package com.medcollect;

import static com.medcollect.Support.trim;

import java.util.List;
import java.util.Map;

record ParseScope(String classCode, String className, String relation, BusinessCatalog.Option target) {
    private record Focus(String prompt, List<String> headings) {}

    private static final Map<String, Focus> DISEASE_CLASSES = Map.of(
            "1001", new Focus("说明疾病的定义、诊断标准和必要鉴别。排除治疗决策、器械植入指征及单纯预后分层。",
                    List.of("诊断", "鉴别", "定义", "diagnos", "definition")),
            "1002", new Focus("说明治疗方案及人群、时机和限制。", List.of("治疗", "方案", "treatment", "therapy")),
            "1003", new Focus("说明辅助检查的方法、用途与适用条件。",
                    List.of("辅助检查", "实验室检查", "影像", "检查", "imaging", "investigation")),
            "1004", new Focus("说明原文支持的用药建议和限制。", List.of("用药", "药物", "药理", "medication", "pharmac")),
            "1005", new Focus("写适合患者阅读的日常自我管理、运动、风险提示和随访。保留适用条件。避免写成诊断流程、药物处方或器械植入方案。",
                    List.of("健康教育", "患者教育", "日常管理", "日常生活", "日常生活管理", "生活方式", "运动", "运动康复", "随访", "自我管理",
                            "education", "lifestyle", "exercise", "follow-up")),
            "1006", new Focus("说明出院后自我管理、何时就医及复诊。", List.of("出院", "复诊", "随访", "discharge", "follow-up")));

    String targetName() { return target == null ? null : target.name(); }

    boolean hasClassFocus() { return "icd10Ids".equals(relation) && DISEASE_CLASSES.containsKey(classCode); }

    String instruction() { return hasClassFocus() ? DISEASE_CLASSES.get(classCode).prompt() : ""; }

    boolean matchesClass(String text) {
        if (!hasClassFocus()) return false;
        String compact = PdfAnalysis.compact(text);
        return DISEASE_CLASSES.get(classCode).headings().stream().anyMatch(compact::contains);
    }

    boolean isStandaloneHeading(String text) {
        String heading = PdfAnalysis.compact(text).replaceFirst("[：:]$","");
        return hasClassFocus() && (heading.equals(PdfAnalysis.compact(className))
                || DISEASE_CLASSES.get(classCode).headings().contains(heading));
    }

    List<String> names() {
        if (target == null) return List.of();
        String name = trim(target.name());
        if ("icd10Ids".equals(relation)) {
            if (name.equals("肥厚型心肌病") || name.equals("肥厚性心肌病")) {
                return List.of(name, "肥厚型心肌病", "肥厚性心肌病", "hypertrophic cardiomyopathy", "HCM").stream().distinct().toList();
            }
            if (name.equals("扩张型心肌病") || name.equals("扩张性心肌病")) {
                return List.of(name, "扩张型心肌病", "扩张性心肌病", "dilated cardiomyopathy", "DCM").stream().distinct().toList();
            }
        }
        return List.of(name);
    }
}
