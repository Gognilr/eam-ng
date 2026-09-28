package com.plant.eam.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PageTypesTest {

    @Test
    @DisplayName("分页默认页码和每页条数符合接口规范")
    void pageDefaultsFollowApiContract() {
        assertThat(new PageQuery()).isEqualTo(new PageQuery(1, 20));
        assertThat(new PageQuery().toMybatisPage().getSize()).isEqualTo(20);
    }

    @Test
    @DisplayName("分页拒绝超出 500 行的请求")
    void pageSizeCannotExceedMaximum() {
        assertThat(new PageQuery(1, 500).size()).isEqualTo(500);
        assertThatThrownBy(() -> new PageQuery(1, 501))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("每页条数必须在 1 到 500 之间");
    }

    @Test
    @DisplayName("分页结果按接口规范返回 items、total、page 和 size")
    void pageResultUsesApiShape() {
        Page<String> page = new Page<>(3, 20);
        page.setTotal(41);
        page.setRecords(List.of("一条"));

        assertThat(PageResult.from(page)).isEqualTo(new PageResult<>(List.of("一条"), 41, 3, 20));
    }
}
