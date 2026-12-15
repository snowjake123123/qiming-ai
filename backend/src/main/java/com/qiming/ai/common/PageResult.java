package com.qiming.ai.common;

import java.util.List;

public record PageResult<T>(long total, List<T> items) {
}
