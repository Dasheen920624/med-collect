package com.medcollect;

import static com.medcollect.Support.*;

import java.net.URI;
import java.util.regex.Pattern;

final class CaptureQuality {
    private static final Pattern FILE = Pattern.compile("(?i)\\.(pdf|docx|txt|xlsx?|csv)$");
    private static final Pattern NAVIGATION = Pattern.compile(
            "(?i)^/(?:col/col\\d+(?:/index\\.s?html?)?|search(?:\\.html?)?|sitemap(?:\\.xml|\\.html?)?)/?$");
    private static final Pattern LABEL = Pattern.compile(
            "(?i)^(?:首页|主页|返回首页|更多|查看更多|了解更多|详情|详见|查看详情|阅读全文|查看原文|原文|下载(?:原文|附件|文件)?|附件|点击下载|"
            + "home|more|read more|view details|full text|download|pdf)[\\s.…>»]*$");
    private static final Pattern ANNOUNCEMENT = Pattern.compile(
            "(?i)立项公示|征文(?:通知|启事)|会议报名|会议(?:通知|邀请函)|学术会务|委员会.{0,12}(?:委员|成员|学组)?名(?:单|录)"
            + "|(?:学会|分会|机构|单位)简介$|^讣告|会员全球奖|(?:年会|大会)$|(?:开幕|闭幕|召开)[！!。]*$|盛大启幕"
            + "|义诊活动[！!。]*$|(?:教授|院士)专访|^ESC\\s+Hot\\s+Line\\b|^(?:CSC|CIT)\\s*20\\d{2}[丨｜|]"
            + "|^《[^》]+》[：:].*(?:创刊|深耕不辍)|^(?:call for (?:papers|abstracts)|conference registration|meeting invitation)\\b");
    private static final Pattern BIBLIOGRAPHY = Pattern.compile(
            "(?im)^[\\p{Zs}\\t]*(?:参考文献|引用本文|引文格式|References\\b|Citation\\s*[:：])");
    private static final Pattern ABSTRACT = Pattern.compile("(?im)^[\\p{Zs}\\t]*(?:摘[\\p{Zs}\\t]*要|Abstract\\b)");
    private static final Pattern FINDINGS = Pattern.compile("(?i)关键词|研究方法|研究结果|结果[：:]|结论[：:]|\\b(?:keywords|methods|results|conclusions)\\s*[:：]");
    private static final Pattern CLINICAL_DOCUMENT = Pattern.compile(
            "(?i)指南|共识|临床路径|诊疗方案|技术规范|操作规范|检查(?:说明|须知)|检验(?:说明|须知)|标本采集|\\b(?:guidelines?|consensus statement|clinical pathway)\\b");
    private static final Pattern CLINICAL_CONTENT = Pattern.compile(
            "(?i)适用范围|适应证|推荐意见|推荐等级|诊断|治疗|技术要求|检查方法|检查前|标本|\\b(?:scope|recommendations|indications)\\b");
    private static final Pattern ACCESS_PAGE = Pattern.compile(
            "(?i)^(?:百度安全验证|安全验证|访问验证|请完成安全验证|Access Denied|Just a moment)[\\s.!。！…]*$");

    private CaptureQuality() {}

    static boolean genericLabel(String title) {
        return trim(title).isBlank() || LABEL.matcher(title.strip()).matches();
    }

    static void requireContentPage(String title) {
        if (ACCESS_PAGE.matcher(trim(title)).matches()) {
            throw bad("来源返回访问验证页。请换用可直接下载的原文地址，或手工上传已取得的原件");
        }
    }

    static String linkIssue(String title, String url) {
        URI uri = httpUri(url);
        String path = uri.getPath();
        if (FILE.matcher(path).find()) return null;
        if (navigation(uri)) return "站点首页、栏目或检索入口";
        return announcement(title);
    }

    static String pageIssue(Records.Acquired material, boolean automatic) {
        if (!"HTML".equals(material.formatCode())) return null;
        String issue = announcement(material.title());
        if (issue != null) return issue;
        String body = trim(material.rawText());
        if (body.isBlank()) return "网页没有可提取的正文";
        if (!automatic) return null;
        if (navigation(httpUri(material.fetchedUrl()))) return "站点首页、栏目或检索入口";
        if (body.codePoints().filter(Character::isLetterOrDigit).limit(160).count() >= 160) {
            boolean citation = !trim(material.externalRef()).isBlank() || BIBLIOGRAPHY.matcher(body).find()
                    || (!trim(material.authors()).isBlank() && !trim(material.publisher()).isBlank());
            boolean abstractFound = ABSTRACT.matcher(body).find() && FINDINGS.matcher(body).find();
            boolean clinical = CLINICAL_DOCUMENT.matcher(material.title()).find() && CLINICAL_CONTENT.matcher(body).find();
            if (citation || abstractFound || clinical) return null;
        }
        return "未找到足够的文献正文、引文或临床说明，确认有效后可按单一网址采集";
    }

    private static boolean navigation(URI uri) {
        String path = uri.getPath();
        return (uri.getRawQuery() == null && (path.isEmpty() || "/".equals(path))) || NAVIGATION.matcher(path).matches();
    }

    private static String announcement(String title) {
        return ANNOUNCEMENT.matcher(trim(title)).find() ? "会务报道、名单、机构介绍或公告" : null;
    }
}
