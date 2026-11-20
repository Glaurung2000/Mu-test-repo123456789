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

/** Ошибки, после которых выбранная пара больше не существует. */
private val FATAL_LESSON_ERRORS = setOf("lesson_not_found", "not_your_lesson", "no_teacher_subject")

class AttendanceViewModel(
    private val repository: AttendanceRepository
) : ViewModel() {

    // Расписание: пары преподавателя, свежие сверху
    var lessons by mutableStateOf<List<LessonSummary>>(emptyList()); private set
    var lessonsLoading by mutableStateOf(false); private set
    var lessonsError by mutableStateOf<String?>(null); private set

    /** Показывать и будущие пары. По умолчанию - только по сегодня включительно. */
    var showFuture by mutableStateOf(false); private set

    // Открытая пара
    var activeLesson by mutableStateOf<LessonDetail?>(null); private set
    var lessonLoading by mutableStateOf(false); private set
    var lessonError by mutableStateOf<String?>(null); private set

    // Журнал сканирований (карточка активной пары)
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

    val activeLessonId: Long? get() = activeLesson?.lesson?.id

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
        lessonsLoading = true
        lessonsError = null
        lessonsJob?.cancel()
        lessonsJob = viewModelScope.launch {
            try {
                lessons = repository.lessons(
                    dateFrom = null,
                    dateTo = if (showFuture) FUTURE_HORIZON_DAYS else null
                )
                AppLog.d("Att", "Список пар: загружено ${lessons.size}")
            } catch (e: Exception) {
                AppLog.w("Att", "Список пар: ошибка ${(e as? ApiException)?.code ?: e.javaClass.simpleName}")
                handleError(e) { lessonsError = it }
            } finally {
                lessonsLoading = false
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
        if (activeLesson?.lesson?.id != lessonId) {
            activeLesson = null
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
                activeLesson = repository.lessonDetail(lessonId)
            } catch (e: Exception) {
                handleError(e) { lessonError = it }
            }
        }
    }

    private fun loadInto(lessonId: Long) {
        lessonLoading = true
        lessonError = null
        lessonJob = viewModelScope.launch {
            try {
                activeLesson = repository.lessonDetail(lessonId)
                AppLog.d("Att", "Пара $lessonId открыта")
            } catch (e: Exception) {
                AppLog.w("Att", "Пара $lessonId: ошибка ${(e as? ApiException)?.code ?: e.javaClass.simpleName}")
                handleError(e) {
                    lessonError = it
                    // Пары на сервере больше нет - закрываем карточку.
                    // Остальные ошибки (сеть, 500) не трогают открытую пару.
                    if ((e as? ApiException)?.code in FATAL_LESSON_ERRORS) {
                        activeLesson = null
                    }
                }
            } finally {
                lessonLoading = false
            }
        }
    }

    // -------------------------------------------------------
    // Отметки
    // -------------------------------------------------------

    fun updateCheckOut(value: Boolean) {
        checkOut = value
    }

    fun onUidScanned(raw: String) {
        val uid = raw.trim().uppercase()
        if (uid.isEmpty()) return
        if (!remember(uid)) {
            AppLog.d("Nfc", "Повтор uid в пределах cooldown — пропуск")
            return
        }

        val lessonId = activeLessonId
        if (lessonId == null) {
            AppLog.d("Att", "Скан без открытой пары")
            add(ScanRow(title = "Пара не открыта", subtitle = "Выберите пару в списке", success = false))
            return
        }

        val placeholder = ScanRow(title = "Отправляем отметку…", subtitle = uid, success = null)
        add(placeholder)

        viewModelScope.launch {
            val row = try {
                val eventType = if (checkOut) "check_out" else "check_in"
                AppLog.d("Att", "Отметка NFC ($eventType), урок $lessonId")
                val result = repository.markByUid(lessonId, uid, eventType)
                reportSuccess(result.fullName, result.eventType, placeholder.time)
            } catch (e: Exception) {
                AppLog.w("Att", "Отметка NFC не удалась: ${(e as? ApiException)?.code ?: e.javaClass.simpleName}")
                handleSession(e)
                ScanRow(
                    title = "Не отмечен",
                    subtitle = errorText(e),
                    success = false,
                    time = placeholder.time
                )
            }
            scans = scans.map { if (it.id == placeholder.id) row else it }
            reloadStudents(lessonId)
        }
    }

    fun markManually(studentId: Long, eventType: String) {
        val lessonId = activeLessonId ?: return
        val placeholder = ScanRow(title = "Отправляем отметку…", subtitle = "", success = null)
        add(placeholder)
        viewModelScope.launch {
            val row = try {
                AppLog.d("Att", "Ручная отметка ($eventType), урок $lessonId")
                val result = repository.markByStudentId(lessonId, studentId, eventType)
                reportSuccess(result.fullName, result.eventType, Instant.now().toString())
            } catch (e: Exception) {
                AppLog.w("Att", "Ручная отметка не удалась: ${(e as? ApiException)?.code ?: e.javaClass.simpleName}")
                handleSession(e)
                ScanRow(
                    title = "Не отмечен",
                    subtitle = errorText(e),
                    success = false,
                    time = placeholder.time
                )
            }
            scans = scans.map { if (it.id == placeholder.id) row else it }
            reloadStudents(lessonId)
        }
    }

    fun unmark(attendanceId: Long, studentName: String?) {
        val lessonId = activeLessonId ?: return
        val placeholder = ScanRow(title = "Снимаем отметку…", subtitle = "", success = null)
        add(placeholder)
        viewModelScope.launch {
            val row = try {
                repository.unmark(attendanceId)
                AppLog.d("Att", "Отметка $attendanceId снята")
                ScanRow(title = studentName ?: "Отметка снята", subtitle = "Отметка снята", success = true)
            } catch (e: Exception) {
                AppLog.w("Att", "Снятие отметки $attendanceId не удалось: ${(e as? ApiException)?.code ?: e.javaClass.simpleName}")
                handleSession(e)
                ScanRow(title = "Не удалось снять", subtitle = errorText(e), success = false)
            }
            scans = scans.map { if (it.id == placeholder.id) row else it }
            reloadStudents(lessonId)
        }
    }

    fun dismissSessionInvalid() { sessionInvalid = false }

    private fun reportSuccess(fullName: String?, eventType: String, time: String): ScanRow =
        ScanRow(
            title = fullName?.takeIf { it.isNotBlank() } ?: "Студент (согласие отозвано)",
            subtitle = if (eventType == "check_out") "Уход" else "Приход",
            success = true,
            time = time
        )

    private fun add(row: ScanRow) {
        scans = (listOf(row) + scans).take(30)
    }

    @Synchronized
    private fun remember(uid: String): Boolean {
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
