// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.TypeConverter

class Converters {
    @TypeConverter
    fun fromCondition(condition: CdCondition): String = condition.name

    @TypeConverter
    fun toCondition(value: String?): CdCondition = CdCondition.fromString(value)
}
