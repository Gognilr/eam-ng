package com.plant.eam.lifecycle.api;

import java.util.Objects;

public record StateTransitionDefinition<D>(
        String sourceState,
        String event,
        String targetState,
        String actionCode,
        String actionName,
        String permissionCode,
        boolean requiresComment,
        boolean onlineOnly,
        boolean stagePass,
        boolean returnToPreviousStage,
        TransitionGuard<D> lightGuard,
        TransitionGuard<D> fullGuard,
        TransitionAction<D> action) {

    public StateTransitionDefinition {
        Objects.requireNonNull(sourceState);
        Objects.requireNonNull(event);
        Objects.requireNonNull(actionCode);
        Objects.requireNonNull(actionName);
        if (returnToPreviousStage == (targetState != null)) {
            throw new IllegalArgumentException("退回转换必须且只能使用动态前序阶段目标");
        }
        if (returnToPreviousStage && !requiresComment) {
            throw new IllegalArgumentException("退回转换必须要求填写意见");
        }
        if (stagePass && (permissionCode != null || requiresComment || onlineOnly)) {
            throw new IllegalArgumentException("阶段自动通过转换不能要求权限、意见或在线操作");
        }
        if (action == null) action = (document, params) -> document;
    }

    public static <D> Builder<D> builder(
            String sourceState,
            String event,
            String targetState,
            String actionCode,
            String actionName) {
        return new Builder<>(sourceState, event, targetState, actionCode, actionName);
    }

    public static final class Builder<D> {
        private final String sourceState;
        private final String event;
        private final String targetState;
        private final String actionCode;
        private final String actionName;
        private String permissionCode;
        private boolean requiresComment;
        private boolean onlineOnly;
        private boolean stagePass;
        private boolean returnToPreviousStage;
        private TransitionGuard<D> lightGuard;
        private TransitionGuard<D> fullGuard;
        private TransitionAction<D> action;

        private Builder(
                String sourceState,
                String event,
                String targetState,
                String actionCode,
                String actionName) {
            this.sourceState = sourceState;
            this.event = event;
            this.targetState = targetState;
            this.actionCode = actionCode;
            this.actionName = actionName;
        }

        public Builder<D> permission(String value) {
            permissionCode = value;
            return this;
        }

        public Builder<D> requiresComment() {
            requiresComment = true;
            return this;
        }

        public Builder<D> onlineOnly() {
            onlineOnly = true;
            return this;
        }

        public Builder<D> stagePass() {
            stagePass = true;
            return this;
        }

        public Builder<D> returnToPreviousStage() {
            returnToPreviousStage = true;
            return this;
        }

        public Builder<D> guards(TransitionGuard<D> light, TransitionGuard<D> full) {
            lightGuard = light;
            fullGuard = full;
            return this;
        }

        public Builder<D> action(TransitionAction<D> value) {
            action = value;
            return this;
        }

        public StateTransitionDefinition<D> build() {
            return new StateTransitionDefinition<>(
                    sourceState,
                    event,
                    targetState,
                    actionCode,
                    actionName,
                    permissionCode,
                    requiresComment,
                    onlineOnly,
                    stagePass,
                    returnToPreviousStage,
                    lightGuard,
                    fullGuard,
                    action);
        }
    }
}
