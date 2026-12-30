package com.plant.eam.asset.app;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.*;
import tools.jackson.databind.ObjectMapper;

public abstract class MissingParametersScenarioFixture {
    protected final void verifySides() {
        var json = new ObjectMapper();
        var fields =
                json.readTree(
                        """
                [{"code":"pressure","required":true,"paired":{"sides":[{"code":"in"},{"code":"out"}]}},
                {"code":"flag","required":true},{"code":"optional"}]
                """);
        var data =
                json.readTree(
                        """
                {"pressure":{"in":0,"out":" "},"flag":false}
                """);
        assertThat(AssetQuality.missing(fields, data)).isEqualTo(1);
        assertThat(AssetQuality.missing(fields, json.createObjectNode())).isEqualTo(3);
    }

    protected final void verifyMeanings() {
        var json = new ObjectMapper();
        var prior =
                json.readTree(
                        """
                [{"code":"p","required":true,"type":"NUMBER","unit":"kPa"},
                 {"code":"serial","required":true}]
                """);
        var current =
                json.readTree(
                        """
                [{"code":"p","required":true,"type":"NUMBER","unit":"MPa"},
                 {"code":"serial","required":true},{"code":"added","required":true}]
                """);
        var values = json.createObjectNode().put("p", 0);
        assertThat(AssetQuality.missingFor(prior, current, values)).isEqualTo(3);
        assertThat(AssetQuality.missingFor(prior, prior, values)).isEqualTo(1);
    }
}
