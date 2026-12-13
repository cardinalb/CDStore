// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import androidx.room.TypeConverter

/**
 * Room [TypeConverter] adapters registered on [CdDatabase].
 *
 * Persists [CdCondition] values as their stable enum [CdCondition.name] strings and decodes them
 * through [CdCondition.fromString] so legacy, null, or imported Goldmine aliases degrade safely
 * to [CdCondition.UNSPECIFIED].
 */
class Converters {
    @TypeConverter
    fun fromCondition(condition: CdCondition): String = condition.name

    @TypeConverter
    fun toCondition(value: String?): CdCondition = CdCondition.fromString(value)
}
