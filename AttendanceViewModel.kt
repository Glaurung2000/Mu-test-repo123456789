package com.example.attendanceapp.ui.attendance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.attendanceapp.data.ApiException
import com.example.attendanceapp.data.AttendanceRepository
import com.example.attendanceapp.data.LessonDetail
import com.example.attendanceapp.data.LessonSummary
import com.example.attendanceapp.data.errorText
import com.example.attendanceapp.ui.DateFormats
import com.example.attendanceapp.util.AppLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Строка журнала отметок: `success == null`, пока ответ сервера не пришёл. */
data class ScanRow(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val subtitle: String,
    val success: Boolean?,
    val time: String = Instant.now().toString()
)

// R1-2: строковые коды ошибок вынесены в константы
private object ApiErrorCode {
    const val LESSON_NOT_FOUND = "lesson_not_found"
    const val NOT_YOUR_LESSON = "not_your_lesson"
    const val NO_TEACHER_SUBJECT = "no_teacher_subject"
}

// R1-2: события отметки — enum с apiValue вместо магических строк
private enum class EventType(val apiValue: String) {
    CHECK_IN("check_in"),
    CHECK_OUT("check_out");

    companion object {
        fun of(checkOut: Boolean): EventType = if (checkOut) CHECK_OUT else CHECK_IN
    }
}

/** Ошибки, после которых выбранная пара больше не существует. */
private val FATAL_LESSON_ERRORS = setOf(
    ApiErrorCode.LESSON_NOT_FOUND,
    ApiErrorCode.NOT_YOUR_LESSON,
    ApiErrorCode.NO_TEACHER_SUBJECT
)

/**
 * R1-3: состояние блока «расписание + открытая пара» описано одной моделью.
 * Журнал сканов (`scans`) и флаг `checkOut` оставлены отдельными полями,
 * так как обновляются чаще и не образуют с остальными противоречивых комбинаций.
 */
data class AttendanceUiState(
    val lessons: List<LessonSummary> = emptyList(),
    val lessonsLoading: Boolean = false,
    val lessonsError: String? = null,
    val activeLesson: LessonDetail? = null,
    val lessonLoading: Boolean = false,
    val lessonError: String? = null
)

class AttendanceViewModel(
    private val repository: AttendanceRepository
) : ViewModel() {

    // R1-3: единая модель состояния для расписания и открытой пары
    var ui by mutableStateOf(AttendanceUiState())
        private set

    /** Показывать и будущие пары. По умолчанию - только по сегодня включительно. */
    var showFuture by mutableStateOf(false); private set

    // Журнал сканирований (карточка активной пары) — обновляется часто, оставлен отдельно
    var scans by mutableStateOf<List<ScanRow>>(emptyList()); private set
    var checkOut by mutableStateOf(false); private set

    /** Сессия недействительна - показываем диалог перерегистрации. */
    var sessionInvalid by mutableStateOf(false); private set

    private var lessonJob: Job? = null
    private var lessonsJob: Job? = null
    private var studentsJob: Job? = null

    /** Время последнего сканирования каждого UID: `[uid] → timestamp (millis)`. */
    private val recentScans = mutableMapOf<String, Long>()
    private val UID_COOLDOWN_MS = 1500L

    val activeLessonId: Long? get() = ui.activeLesson?.lesson?.id

    /** Последняя строка журнала - для вибрации при скане. */
    val newestScan: ScanRow? get() = scans.firstOrNull()

    init {
        refreshLessons()
    }

    // -------------------------------------------------------
    // Расписание
    // -------------------------------------------------------

    fun toggleFuture(show: Boolean) {
        if (showFuture == show) return
        showFuture = show
        refreshLessons()
    }

    /**
     * Пары преподавателя. Без галочки "Будущие" - всё по сегодня включительно,
     * свежие сверху; с галочкой сервер добавляет пары на будущие даты.
     */
    fun refreshLessons() {
        ui = ui.copy(lessonsLoading = true, lessonsError = null)
        lessonsJob?.cancel()
        lessonsJob = viewModelScope.launch {
            try {
                val loaded = repository.lessons(
                    dateFrom = null,
                    dateTo = if (showFuture) FUTURE_HORIZON_DAYS else null
                )
                ui = ui.copy(lessons = loaded)
                AppLog.d("Att", "Список пар: загружено ${loaded.size}")
            } catch (e: Exception) {
                AppLog.w("Att", "Список пар: ошибка ${(e as? ApiException)?.code ?: e.javaClass.simpleName}")
                handleError(e) { ui = ui.copy(lessonsError = it) }
            } finally {
                ui = ui.copy(lessonsLoading = false)
            }
        }
    }

    fun openLesson(lessonId: Long) {
        loadLessonDetail(lessonId)
    }

    /** Перечитать карточку пары с сервера. */
    fun refreshLesson(id: Long? = null) {
        val target = id ?: activeLessonId ?: return
        loadLessonDetail(target)
    }

    private fun loadLessonDetail(lessonId: Long) {
        lessonJob?.cancel()
        // Пока грузится новая пара, старые студенты на экране не должны висеть
        if (ui.activeLesson?.lesson?.id != lessonId) {
            ui = ui.copy(activeLesson = null)
            scans = emptyList()
        }
        loadInto(lessonId)
    }

    /**
     * Обновление студентов после отметки: отдельная задача, чтобы не отменять
     * только что завершённую отправку из того же экрана.
     */
    private fun reloadStudents(lessonId: Long) {
        if (activeLessonId != lessonId) return
        studentsJob?.cancel()
        studentsJob = viewModelScope.launch {
            try {
                ui = ui.copy(activeLesson = repository.lessonDetail(lessonId))
            } catch (e: Exception) {
                handleError(e) { ui = ui.copy(lessonError = it) }
            }
        }
    }

    private fun loadInto(lessonId: Long) {
        ui = ui.copy(lessonLoading = true, lessonError = null)
        lessonJob = viewModelScope.launch {
            try {
                ui = ui.copy(activeLesson = repository.lessonDetail(lessonId))
                AppLog.d("Att", "Пара $lessonId открыта")
            } catch (e: Exception) {
                AppLog.w("Att", "Пара $lessonId: ошибка ${(e as? ApiException)?.code ?: e.javaClass.simpleName}")
                handleError(e) {
                    ui = ui.copy(lessonError = it)
                    // Пары на сервере больше нет - закрываем карточку.
                    // Остальные ошибки (сеть, 500) не трогают открытую пару.
                    if ((e as? ApiException)?.code in FATAL_LESSON_ERRORS) {
                        ui = ui.copy(activeLesson = null)
                    }
                }
            } finally {
                ui = ui.copy(lessonLoading = false)
            }
        }
    }

    // -------------------------------------------------------
    // Отметки
    // -------------------------------------------------------

    fun updateCheckOut(value: Boolean) {
        checkOut = value
    }

    // R1-4: onUidScanned разбит на validateUid / passCooldown / markByUid / applyResult
    fun onUidScanned(raw: String) {
        val uid = validateUid(raw) ?: return
        if (!passCooldown(uid)) {
            AppLog.d("Nfc", "Повтор uid в пределах cooldown — пропуск")
            return
        }
        val lessonId = activeLessonId
        if (lessonId == null) {
            AppLog.d("Att", "Скан без открытой пары")
            add(ScanRow(title = "Пара не открыта", subtitle = "Выберите пару в списке", success = false))
            return
        }
        markByUid(lessonId, uid)
    }

    private fun validateUid(raw: String): String? {
        val uid = raw.trim().uppercase()
        return uid.ifEmpty { null }
    }

    private fun markByUid(lessonId: Long, uid: String) {
        val placeholder = ScanRow(title = "Отправляем отметку…", subtitle = uid, success = null)
        runMarkOperation(placeholder) {
            val eventType = EventType.of(checkOut).apiValue
            AppLog.d("Att", "Отметка NFC ($eventType), урок $lessonId")
            applyResult(repository.markByUid(lessonId, uid, eventType), placeholder)
        }
    }

    fun markManually(studentId: Long, eventType: String) {
        val lessonId = activeLessonId ?: return
        val placeholder = ScanRow(title = "Отправляем отметку…", subtitle = "", success = null)
        runMarkOperation(placeholder) {
            AppLog.d("Att", "Ручная отметка ($eventType), урок $lessonId")
            val result = repository.markByStudentId(lessonId, studentId, eventType)
            reportSuccess(result.fullName, result.eventType, placeholder.time)
        }
    }

    fun unmark(attendanceId: Long, studentName: String?) {
        val lessonId = activeLessonId ?: return
        val placeholder = ScanRow(title = "Снимаем отметку…", subtitle = "", success = null)
        runMarkOperation(placeholder) {
            repository.unmark(attendanceId)
            AppLog.d("Att", "Отметка $attendanceId снята")
            ScanRow(title = studentName ?: "Отметка снята", subtitle = "Отметка снята", success = true)
        }
    }

    // R1-1: общий каркас трёх методов отметки вынесен в одну функцию
    private fun runMarkOperation(placeholder: ScanRow, block: suspend () -> ScanRow) {
        add(placeholder)
        viewModelScope.launch {
            val row = try {
                block()
            } catch (e: Exception) {
                AppLog.w("Att", "Отметка не удалась: ${(e as? ApiException)?.code ?: e.javaClass.simpleName}")
                handleSession(e)
                failureRow(e, placeholder.time)
            }
            scans = scans.map { if (it.id == placeholder.id) row else it }
            activeLessonId?.let { reloadStudents(it) }
        }
    }

    // R1-1: единая функция для неуспешной строки журнала
    private fun failureRow(e: Exception, time: String): ScanRow =
        ScanRow(title = "Не отмечен", subtitle = errorText(e), success = false, time = time)

    private fun applyResult(result: MarkResult, placeholder: ScanRow): ScanRow =
        reportSuccess(result.fullName, result.eventType, placeholder.time)

    fun dismissSessionInvalid() { sessionInvalid = false }

    private fun reportSuccess(fullName: String?, eventType: String, time: String): ScanRow =
        ScanRow(
            title = fullName?.takeIf { it.isNotBlank() } ?: "Студент (согласие отозвано)",
            subtitle = if (eventType == EventType.CHECK_OUT.apiValue) "Уход" else "Приход",
            success = true,
            time = time
        )

    private fun add(row: ScanRow) {
        scans = (listOf(row) + scans).take(30)
    }

    // R1-5: remember переименован в passCooldown + KDoc
    /**
     * true, если UID не сканировался в пределах [UID_COOLDOWN_MS] (мс).
     * Обновляет время последнего сканирования и периодически чистит устаревшие записи.
     */
    @Synchronized
    private fun passCooldown(uid: String): Boolean {
        val now = System.currentTimeMillis()
        val last = recentScans[uid]
        if (last != null && now - last < UID_COOLDOWN_MS) return false
        recentScans[uid] = now
        if (recentScans.size > 20) {
            val cutoff = now - UID_COOLDOWN_MS * 2
            recentScans.entries.removeAll { it.value < cutoff }
        }
        return true
    }

    private fun handleSession(e: Exception) {
        if ((e as? ApiException)?.requiresReregistration == true) {
            AppLog.w("Att", "Сессия недействительна: ${(e as ApiException).code}")
            sessionInvalid = true
        }
    }

    private fun handleError(e: Exception, show: (String) -> Unit) {
        if ((e as? ApiException)?.requiresReregistration == true) {
            sessionInvalid = true
        } else {
            show(errorText(e))
        }
    }

    private companion object {
        /** Верхняя граница для галочки "Будущие": месяц вперёд от сегодня. */
        val FUTURE_HORIZON_DAYS: String
            get() = LocalDate.parse(DateFormats.todayIso()).plusDays(30).toString()
    }
}
