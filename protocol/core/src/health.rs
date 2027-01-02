use serde::{Deserialize, Serialize};
use serde_json::Value;
use time::{format_description::well_known::Rfc3339, OffsetDateTime};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Measurement {
    pub schema_version: u32,
    pub record_id: String,
    pub revision: u32,
    pub source_device_id: String,
    pub source_provider: String,
    pub metric: String,
    pub start_utc: String,
    pub end_utc: String,
    pub value: Option<f64>,
    pub unit: String,
    pub quality: String,
    pub origin: String,
    pub timezone_id: String,
    pub source_boot_id: String,
    pub source_monotonic_nanos: Option<String>,
    pub workout_id: Option<String>,
    pub algorithm_version: Option<String>,
    #[serde(default)]
    pub timestamp_uncertainty_ms: u32,
    #[serde(default)]
    pub deleted: bool,
    #[serde(default)]
    pub details: Option<Value>,
}

pub const METRICS: &[(&str, &str)] = &[
    ("steps", "count"),
    ("steps_daily", "count"),
    ("distance", "m"),
    ("distance_daily", "m"),
    ("heart_rate", "bpm"),
    ("floors", "count"),
    ("floors_daily", "count"),
    ("elevation_gain", "m"),
    ("elevation_loss", "m"),
    ("calories_daily_total", "kcal"),
    ("calories_workout_total", "kcal"),
    ("speed", "m/s"),
    ("pace", "s/m"),
    ("cadence", "count/min"),
    ("swim_laps", "count"),
    ("swim_strokes", "count"),
    ("repetitions", "count"),
    ("oxygen_saturation", "%"),
    ("body_fat_percentage", "%"),
    ("fat_free_mass", "kg"),
    ("body_fat_mass", "kg"),
    ("skeletal_muscle_mass", "kg"),
    ("skeletal_muscle_ratio", "%"),
    ("body_water", "L"),
    ("estimated_bmr", "kcal/day"),
    ("impedance", "ohm"),
    ("impedance_phase", "degree"),
    ("skin_temperature", "degC"),
    ("ambient_temperature", "degC"),
    ("ibi", "ms"),
    ("hrv_sdnn", "ms"),
    ("hrv_rmssd", "ms"),
    ("raw_ppg", "structured"),
    ("raw_accelerometer", "structured"),
    ("raw_ecg", "structured"),
    ("sweat_loss", "mL"),
    ("sleep", "structured"),
    ("sleep_stages", "structured"),
    ("stress_score", "score"),
    ("energy_score", "score"),
    ("resting_heart_rate", "bpm"),
    ("weight", "kg"),
    ("height", "m"),
    ("bmi", "kg/m2"),
    ("water_intake", "mL"),
    ("nutrition", "structured"),
    ("blood_pressure", "structured"),
    ("blood_glucose", "mmol/L"),
    ("vo2_max", "mL/kg/min"),
    ("clinical_result", "structured"),
    ("workout", "structured"),
    ("route", "structured"),
    ("collection_gap", "structured"),
    ("bia", "structured"),
];

impl Measurement {
    pub fn validate(&self) -> Result<(), &'static str> {
        if self.schema_version != 1 {
            return Err("unknown_schema");
        }
        if self.revision == 0 || self.revision > i32::MAX as u32 {
            return Err("invalid_revision");
        }
        for s in [
            &self.record_id,
            &self.source_device_id,
            &self.source_provider,
            &self.source_boot_id,
            &self.timezone_id,
        ] {
            if s.is_empty() || s.len() > 128 || s.chars().any(char::is_control) {
                return Err("invalid_identifier");
            }
        }
        if ![
            "wear_health_services",
            "samsung_sensor",
            "manual",
            "android_history",
            "annex_derived",
        ]
        .contains(&self.source_provider.as_str())
        {
            return Err("unknown_provider");
        }
        let expected_unit = METRICS
            .iter()
            .find(|(m, _)| *m == self.metric)
            .ok_or("unknown_metric")?
            .1;
        if self.unit != expected_unit {
            return Err("invalid_unit");
        }
        if ![
            "valid",
            "uncertain",
            "invalid_contact",
            "unavailable",
            "estimated",
        ]
        .contains(&self.quality.as_str())
        {
            return Err("invalid_quality");
        }
        if !["measured", "entered", "imported", "derived"].contains(&self.origin.as_str()) {
            return Err("invalid_origin");
        }
        if self.origin == "derived"
            && self
                .algorithm_version
                .as_ref()
                .is_none_or(|s| s.is_empty() || s.len() > 64)
        {
            return Err("missing_algorithm");
        }
        if self.source_provider == "manual" && self.origin != "entered" {
            return Err("origin_mismatch");
        }
        if self.source_provider == "android_history" && self.origin != "imported" {
            return Err("origin_mismatch");
        }
        if let Some(nanos) = &self.source_monotonic_nanos {
            if nanos.is_empty()
                || nanos.len() > 20
                || !nanos.bytes().all(|b| b.is_ascii_digit())
                || nanos.parse::<u64>().is_err()
            {
                return Err("invalid_monotonic_time");
            }
        }
        let start =
            OffsetDateTime::parse(&self.start_utc, &Rfc3339).map_err(|_| "invalid_timestamp")?;
        let end =
            OffsetDateTime::parse(&self.end_utc, &Rfc3339).map_err(|_| "invalid_timestamp")?;
        if end < start
            || start.offset() != time::UtcOffset::UTC
            || end.offset() != time::UtcOffset::UTC
        {
            return Err("invalid_interval");
        }
        if !self.deleted {
            if self.quality == "invalid_contact" || self.quality == "unavailable" {
                return Err("invalid_sensor_status");
            }
            if expected_unit == "structured" {
                if self.value.is_some() || !self.details.as_ref().is_some_and(Value::is_object) {
                    return Err("invalid_structure");
                }
            } else if !self.value.is_some_and(f64::is_finite) {
                return Err("invalid_value");
            }
        }
        if self
            .details
            .as_ref()
            .is_some_and(|d| serde_json::to_vec(d).map_or(true, |v| v.len() > 4096))
        {
            return Err("details_too_large");
        }
        if self
            .workout_id
            .as_ref()
            .is_some_and(|s| s.is_empty() || s.len() > 128)
        {
            return Err("invalid_workout_id");
        }
        if !self.deleted && self.metric == "route" {
            if self.workout_id.is_none() {
                return Err("route_requires_workout");
            }
            let points = self
                .details
                .as_ref()
                .and_then(|d| d["points"].as_array())
                .ok_or("invalid_route")?;
            if points.is_empty() || points.len() > 20 {
                return Err("invalid_route_size");
            }
            for point in points {
                if !point["latitude"]
                    .as_f64()
                    .is_some_and(|v| v.is_finite() && (-90.0..=90.0).contains(&v))
                    || !point["longitude"]
                        .as_f64()
                        .is_some_and(|v| v.is_finite() && (-180.0..=180.0).contains(&v))
                {
                    return Err("invalid_coordinates");
                }
                let at = point["atUtc"]
                    .as_str()
                    .and_then(|s| OffsetDateTime::parse(s, &Rfc3339).ok())
                    .ok_or("invalid_route_time")?;
                if at < start || at > end || at.offset() != time::UtcOffset::UTC {
                    return Err("invalid_route_interval");
                }
            }
        }
        Ok(())
    }
    pub fn healthkit_mapping(&self) -> Option<(&'static str, f64)> {
        if self.deleted || self.quality != "valid" || self.workout_id.is_some() {
            return None;
        }
        let value = self.value?;
        match self.metric.as_str() {
            "steps" => Some(("stepCount", value)),
            // Unclassified Health Services distance stays local; exercise totals never duplicate passive intervals.
            "heart_rate" => Some(("heartRate", value)),
            "oxygen_saturation" if (0.0..=100.0).contains(&value) => {
                Some(("oxygenSaturation", value / 100.0))
            }
            "body_fat_percentage" if (0.0..=100.0).contains(&value) => {
                Some(("bodyFatPercentage", value / 100.0))
            }
            "fat_free_mass" => Some(("leanBodyMass", value)),
            "weight" if self.origin == "entered" => Some(("bodyMass", value)),
            "height" if self.origin == "entered" => Some(("height", value)),
            _ => None,
        }
    }
}
