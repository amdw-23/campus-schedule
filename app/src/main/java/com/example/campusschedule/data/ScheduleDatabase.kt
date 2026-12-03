package com.example.campusschedule.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "semesters")
internal data class SemesterEntity(
    @PrimaryKey val id: String,
    val name: String,
    val startDateEpochDay: Long?,
    val weekCount: Int,
    val periodCount: Int,
    val academicTerm: String?,
    val school: String?,
    val selected: Boolean,
) {
    fun toConfig() = SemesterConfig(
        id, name, startDateEpochDay?.let(LocalDate::ofEpochDay), weekCount, periodCount,
        academicTerm, school,
    )
}

@Entity(
    tableName = "courses",
    foreignKeys = [ForeignKey(
        entity = SemesterEntity::class, parentColumns = ["id"], childColumns = ["semesterId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["semesterId", "day", "startPeriod"])],
)
internal data class CourseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val semesterId: String,
    val name: String,
    val teacher: String?,
    val location: String?,
    val day: DayOfWeek,
    val startPeriod: Int,
    val endPeriod: Int,
    val color: CourseColor,
    val building: String?,
    val classroom: String?,
    val sourceWarnings: String?,
)

@Entity(
    tableName = "course_week_ranges",
    primaryKeys = ["courseId", "position"],
    foreignKeys = [ForeignKey(
        entity = CourseEntity::class, parentColumns = ["id"], childColumns = ["courseId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class CourseWeekEntity(
    val courseId: Long,
    val position: Int,
    val startWeek: Int,
    val endWeek: Int,
    val pattern: WeekPattern,
)

internal data class CourseRecord(
    @Embedded val course: CourseEntity,
    @Relation(parentColumn = "id", entityColumn = "courseId") val weeks: List<CourseWeekEntity>,
) {
    fun toCourse() = ScheduledCourse(
        course.id, course.semesterId, course.name, course.teacher, course.location, course.day,
        course.startPeriod, course.endPeriod,
        weeks.sortedBy { it.position }.map { CourseWeekRange(it.startWeek, it.endWeek, it.pattern) },
        course.color, course.building, course.classroom, course.sourceWarnings,
    )
}

@Dao
internal interface CourseDao {
    @Transaction
    @Query("SELECT * FROM courses WHERE semesterId = :semesterId ORDER BY day, startPeriod, id")
    fun observeAll(semesterId: String): Flow<List<CourseRecord>>

    @Transaction
    @Query("SELECT * FROM courses WHERE semesterId = :semesterId ORDER BY day, startPeriod, id")
    suspend fun readAll(semesterId: String): List<CourseRecord>

    @Insert
    suspend fun insert(course: CourseEntity): Long

    @Insert
    suspend fun insertAll(courses: List<CourseEntity>): List<Long>

    @Update
    suspend fun update(course: CourseEntity): Int

    @Insert
    suspend fun insertWeeks(weeks: List<CourseWeekEntity>)

    @Query("DELETE FROM course_week_ranges WHERE courseId = :courseId")
    suspend fun deleteWeeks(courseId: Long)

    @Query("DELETE FROM courses WHERE semesterId = :semesterId AND id = :id")
    suspend fun delete(semesterId: String, id: Long): Int

    @Query("DELETE FROM courses WHERE semesterId = :semesterId")
    suspend fun deleteAll(semesterId: String)
}

@Dao
internal interface SemesterDao {
    @Query("SELECT * FROM semesters ORDER BY selected DESC, startDateEpochDay DESC, name, id")
    fun observeAll(): Flow<List<SemesterEntity>>

    @Query("SELECT * FROM semesters WHERE id = :id")
    suspend fun find(id: String): SemesterEntity?

    @Insert
    suspend fun insert(semester: SemesterEntity)

    @Update
    suspend fun update(semester: SemesterEntity)

    @Query("UPDATE semesters SET selected = CASE WHEN id = :id THEN 1 ELSE 0 END")
    suspend fun select(id: String)
}

@Database(
    entities = [SemesterEntity::class, CourseEntity::class, CourseWeekEntity::class],
    version = 3,
    exportSchema = true,
)
abstract class ScheduleDatabase : RoomDatabase() {
    internal abstract fun courseDao(): CourseDao
    internal abstract fun semesterDao(): SemesterDao

    companion object {
        private var instance: ScheduleDatabase? = null

        @Synchronized
        fun getInstance(context: Context): ScheduleDatabase =
            instance ?: open(context, "schedule.db").also { instance = it }

        internal fun open(context: Context, databaseName: String): ScheduleDatabase = Room.databaseBuilder(
            context.applicationContext,
            ScheduleDatabase::class.java,
            databaseName,
        ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build()
    }
}

internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE courses ADD COLUMN building TEXT")
        db.execSQL("ALTER TABLE courses ADD COLUMN classroom TEXT")
        db.execSQL("ALTER TABLE courses ADD COLUMN sourceWarnings TEXT")
    }
}

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE semesters (
                id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, startDateEpochDay INTEGER,
                weekCount INTEGER NOT NULL, periodCount INTEGER NOT NULL, academicTerm TEXT,
                school TEXT, selected INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("""
            INSERT INTO semesters (id, name, weekCount, periodCount, selected)
            SELECT DISTINCT semesterId, ?, ?, ?, CASE WHEN semesterId = ? THEN 1 ELSE 0 END FROM courses
        """.trimIndent(), arrayOf<Any>("旧课表", MAX_TEACHING_WEEKS, DEFAULT_PERIOD_COUNT, SemesterConfig.Default.id))
        db.execSQL("""
            CREATE TABLE courses_v2 (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, semesterId TEXT NOT NULL, name TEXT NOT NULL,
                teacher TEXT, location TEXT, day TEXT NOT NULL, startPeriod INTEGER NOT NULL,
                endPeriod INTEGER NOT NULL, color TEXT NOT NULL,
                FOREIGN KEY(semesterId) REFERENCES semesters(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("""
            INSERT INTO courses_v2 (id, semesterId, name, teacher, location, day, startPeriod, endPeriod, color)
            SELECT id, semesterId, name, teacher, location, day, startPeriod, endPeriod, color FROM courses
        """.trimIndent())
        db.execSQL("CREATE TEMP TABLE legacy_weeks AS SELECT id, startWeek, endWeek, weekPattern FROM courses")
        db.execSQL("DROP TABLE courses")
        db.execSQL("ALTER TABLE courses_v2 RENAME TO courses")
        db.execSQL("CREATE INDEX index_courses_semesterId_day_startPeriod ON courses(semesterId, day, startPeriod)")
        db.execSQL("""
            CREATE TABLE course_week_ranges (
                courseId INTEGER NOT NULL, position INTEGER NOT NULL, startWeek INTEGER NOT NULL,
                endWeek INTEGER NOT NULL, pattern TEXT NOT NULL, PRIMARY KEY(courseId, position),
                FOREIGN KEY(courseId) REFERENCES courses(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("""
            INSERT INTO course_week_ranges (courseId, position, startWeek, endWeek, pattern)
            SELECT id, 0, startWeek, endWeek, weekPattern FROM legacy_weeks
        """.trimIndent())
        db.execSQL("DROP TABLE legacy_weeks")
    }
}
