package com.plant.eam.org.imports;

import com.plant.eam.common.imports.ImportColumn;
import com.plant.eam.common.imports.ImportContext;
import com.plant.eam.common.imports.ImportFieldError;
import com.plant.eam.common.imports.ImportRow;
import com.plant.eam.common.imports.ImportValueType;
import com.plant.eam.common.imports.RowResult;
import com.plant.eam.common.security.UserPrincipal;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

final class OrgImportSupport {

    private OrgImportSupport() {}

    static void requireOperator(ImportContext context, List<String> permissions) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserPrincipal principal)
                || context.operatorId() == null
                || !context.operatorId().equals(principal.userId())) {
            throw new AccessDeniedException("导入操作人与当前登录用户不一致");
        }
        Set<String> authorities =
                authentication.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (!authorities.containsAll(permissions)) {
            throw new AccessDeniedException("当前用户缺少导入所需权限");
        }
    }

    static ImportColumn column(
            String code, String name, ImportValueType type, boolean required, String description) {
        return new ImportColumn(code, name, type, required, null, null, description);
    }

    static String text(ImportRow row, String column) {
        Object value = row.values().get(column);
        if (value == null) {
            return null;
        }
        String normalized = value.toString().strip();
        return normalized.isEmpty() ? null : normalized;
    }

    static String requiredText(
            ImportRow row, String column, String label, List<ImportFieldError> errors) {
        String value = text(row, column);
        if (value == null) {
            errors.add(new ImportFieldError(column, label + "不能为空"));
        }
        return value;
    }

    static List<String> codes(ImportRow row, String column, List<ImportFieldError> errors) {
        String value = text(row, column);
        if (value == null) {
            return List.of();
        }
        String[] parts = value.split(";", -1);
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String part : parts) {
            String code = part.strip();
            if (code.isEmpty()) {
                errors.add(new ImportFieldError(column, "编码列表中存在空项"));
                continue;
            }
            if (!result.add(code)) {
                errors.add(new ImportFieldError(column, "编码列表中存在重复项"));
            }
        }
        return List.copyOf(result);
    }

    static LocalDate date(
            ImportRow row,
            String column,
            String label,
            boolean required,
            List<ImportFieldError> errors) {
        Object value = row.values().get(column);
        if (value == null || value.toString().isBlank()) {
            if (required) {
                errors.add(new ImportFieldError(column, label + "不能为空"));
            }
            return null;
        }
        try {
            if (value instanceof LocalDate date) {
                return date;
            }
            if (value instanceof LocalDateTime dateTime) {
                return dateTime.toLocalDate();
            }
            return LocalDate.parse(value.toString().strip());
        } catch (RuntimeException exception) {
            errors.add(new ImportFieldError(column, label + "格式应为 yyyy-MM-dd"));
            return null;
        }
    }

    static Boolean bool(
            ImportRow row,
            String column,
            String label,
            boolean required,
            List<ImportFieldError> errors) {
        Object value = row.values().get(column);
        if (value == null || value.toString().isBlank()) {
            if (required) {
                errors.add(new ImportFieldError(column, label + "必须填写"));
            }
            return null;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        String normalized = value.toString().strip().toLowerCase(Locale.ROOT);
        if ("true".equals(normalized)) {
            return true;
        }
        if ("false".equals(normalized)) {
            return false;
        }
        errors.add(new ImportFieldError(column, label + "只能填写 true 或 false"));
        return null;
    }

    static Integer integer(
            ImportRow row, String column, String label, List<ImportFieldError> errors) {
        Object value = row.values().get(column);
        if (value == null || value.toString().isBlank()) {
            return null;
        }
        try {
            if (value instanceof Number number) {
                return new BigDecimal(number.toString()).intValueExact();
            }
            return Integer.valueOf(value.toString().strip());
        } catch (RuntimeException exception) {
            errors.add(new ImportFieldError(column, label + "必须为整数"));
            return null;
        }
    }

    static RowResult result(List<ImportFieldError> errors) {
        return new RowResult(errors);
    }

    static void requireValid(RowResult result) {
        if (!result.valid()) {
            throw new IllegalArgumentException("导入行未通过预校验");
        }
    }

    static List<ImportFieldError> errors() {
        return new ArrayList<>();
    }
}
