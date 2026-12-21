package com.company.hrms.astra.recruit.model;

import com.company.hrms.astra.hr.security.FieldMask;
import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.LocalDate;
import java.util.regex.Pattern;

/** 两种网关共享的不可变简历投影，只保留允许进入工具结果的字段。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ResumeSummary(String resumeId, String candidateName, @JsonAlias("phone") String maskedPhone,
                            String jobTitle, String deptId, String deptName, String education, int experienceYears,
                            String skillsSummary, LocalDate appliedDate, String status) {
    private static final Pattern PRIVATE_NUMBER = Pattern.compile(
            "(?<![0-9])(?:[0-9]{17}[0-9Xx]|[0-9]{3}[- ]?[0-9]{4}[- ]?[0-9]{4})(?![0-9])");

    public ResumeSummary {
        SpiChecks.text(resumeId, "resumeId");
        SpiChecks.text(deptId, "deptId");
        SpiChecks.require(appliedDate != null && experienceYears >= 0, "resume");
        // 不能信任上游的 maskedPhone 字段名，简历自由文本也可能夹带联系方式或证件号。
        maskedPhone = FieldMask.maskPhone(maskedPhone);
        candidateName = scrub(candidateName);
        jobTitle = scrub(jobTitle);
        deptName = scrub(deptName);
        education = scrub(education);
        skillsSummary = scrub(skillsSummary);
        status = scrub(status);
        SpiChecks.require(!PRIVATE_NUMBER.matcher(resumeId).find() && !PRIVATE_NUMBER.matcher(deptId).find(),
                "resume.identifiers");
    }

    private static String scrub(String text) {
        return text == null ? "" : PRIVATE_NUMBER.matcher(text).replaceAll("****");
    }
}
