package com.plant.eam.iam.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.domain.IamErrors;
import org.springframework.stereotype.Service;

@Service
public class PasswordPolicyService {

    private final ParamApi paramApi;

    public PasswordPolicyService(ParamApi paramApi) {
        this.paramApi = paramApi;
    }

    public void requireCompliant(String password) {
        int minLength = paramApi.requiredInteger("iam.password.min-length");
        int minClasses = paramApi.requiredInteger("iam.password.min-classes");
        if (password.codePointCount(0, password.length()) < minLength) {
            throw new BizException(IamErrors.PASSWORD_TOO_SHORT);
        }
        int classes = 0;
        if (password.codePoints().anyMatch(Character::isUpperCase)) classes++;
        if (password.codePoints().anyMatch(Character::isLowerCase)) classes++;
        if (password.codePoints().anyMatch(Character::isDigit)) classes++;
        if (password.codePoints().anyMatch(codePoint -> !Character.isLetterOrDigit(codePoint)))
            classes++;
        if (classes < minClasses) {
            throw new BizException(IamErrors.PASSWORD_COMPLEXITY);
        }
    }
}
