package com.plant.eam.iam.security;

/** Principal used for certificate-authenticated device-only mobile endpoints. */
public record DevicePrincipal(TerminalContext terminal) {}
