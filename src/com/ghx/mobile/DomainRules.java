package com.ghx.mobile;

/** Which hostnames are routed through the local line selector. */
public final class DomainRules {
    private static final String[] SUFFIXES = {
            "github.com",
            "githubusercontent.com",
            "githubassets.com",
            "github.io",
            "githubapp.com",
            "githubcopilot.com",
            "github.dev",
            "ghcr.io",
            "github.blog"
    };

    private DomainRules() {
    }

    public static boolean isAccelerated(String host) {
        if (host == null) {
            return false;
        }
        String h = host.toLowerCase();
        if (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        for (String suffix : SUFFIXES) {
            if (h.equals(suffix) || h.endsWith("." + suffix)) {
                return true;
            }
        }
        return false;
    }
}
