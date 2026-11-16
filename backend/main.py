import csv
import io
import random
import sqlite3
from datetime import datetime
from typing import Optional

from fastapi import FastAPI, HTTPException, Header
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import StreamingResponse
from pydantic import BaseModel

DB_PATH = "school_schedule_240424.db"
SEED_VALUE = 240424

app = FastAPI(title="API Расписание уроков и управление заменами (ИС-24, Вариант 4)")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


def get_conn() -> sqlite3.Connection:
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    return conn


def init_db() -> None:
    conn = get_conn()
    cur = conn.cursor()

    cur.executescript(
        """
        CREATE TABLE IF NOT EXISTS users (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            username TEXT UNIQUE NOT NULL,
            password TEXT NOT NULL,
            role TEXT NOT NULL,
            full_name TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS teachers (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            full_name TEXT NOT NULL,
            subject TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS rooms (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            number TEXT NOT NULL,
            capacity INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS classes (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            name TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS schedule_slots (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            class_id INTEGER NOT NULL,
            subject TEXT NOT NULL,
            teacher_id INTEGER NOT NULL,
            room_id INTEGER NOT NULL,
            lesson_date TEXT NOT NULL,
            lesson_number INTEGER NOT NULL,
            has_substitution INTEGER DEFAULT 0,
            replacement_teacher_id INTEGER DEFAULT NULL,
            replacement_room_id INTEGER DEFAULT NULL
        );

        CREATE TABLE IF NOT EXISTS substitutions (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            slot_id INTEGER NOT NULL,
            absent_teacher_id INTEGER NOT NULL,
            replacement_teacher_id INTEGER NOT NULL,
            replacement_room_id INTEGER NOT NULL,
            reason TEXT NOT NULL,
            created_at TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS notifications (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            message TEXT NOT NULL,
            created_at TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS homeworks (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            class_id INTEGER NOT NULL,
            subject TEXT NOT NULL,
            task_text TEXT NOT NULL,
            due_date TEXT NOT NULL
        );
        """
    )

    cur.execute("SELECT COUNT(*) FROM users")
    if cur.fetchone()[0] == 0:
        rng = random.Random(SEED_VALUE)

        cur.executemany(
            "INSERT INTO users (username, password, role, full_name) VALUES (?, ?, ?, ?)",
            [
                ("admin", "admin123", "admin", "Завуч Администратор"),
                ("teacher1", "teacher123", "teacher", "Иванов Сергей Петрович"),
                ("teacher2", "teacher123", "teacher", "Смирнова Елена Викторовна"),
            ],
        )

        teachers_data = [
            ("Иванов Сергей Петрович", "Математика"),
            ("Смирнова Елена Викторовна", "Информатика"),
            ("Кузнецов Алексей Андреевич", "Физика"),
            ("Попова Ольга Николаевна", "Русский язык"),
            ("Соколов Дмитрий Игоревич", "История"),
        ]
        cur.executemany("INSERT INTO teachers (full_name, subject) VALUES (?, ?)", teachers_data)

        rooms_data = [
            ("101", 30),
            ("204 (Комп. класс)", 25),
            ("305", 30),
            ("312", 28),
            ("401", 32),
        ]
        cur.executemany("INSERT INTO rooms (number, capacity) VALUES (?, ?)", rooms_data)

        classes_data = [("9А",), ("10Б",), ("11А",)]
        cur.executemany("INSERT INTO classes (name) VALUES (?)", classes_data)

        subjects_pool = ["Математика", "Информатика", "Физика", "Русский язык", "История"]
        dates = ["2026-11-23", "2026-11-24", "2026-11-25"]

        slots = []
        for d in dates:
            for class_id in (1, 2, 3):
                for lesson_num in range(1, 5):
                    t_id = ((class_id + lesson_num + rng.randint(0, 2)) % 5) + 1
                    r_id = ((class_id * lesson_num) % 5) + 1
                    subj = subjects_pool[t_id - 1]
                    slots.append((class_id, subj, t_id, r_id, d, lesson_num, 0, None, None))

        cur.executemany(
            """
            INSERT INTO schedule_slots
            (class_id, subject, teacher_id, room_id, lesson_date, lesson_number, has_substitution, replacement_teacher_id, replacement_room_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            slots,
        )

        cur.executemany(
            "INSERT INTO homeworks (class_id, subject, task_text, due_date) VALUES (?, ?, ?, ?)",
            [
                (1, "Математика", "Решить № 142–146 из задачника", "2026-11-26"),
                (2, "Информатика", "Написать парсер CSV на Python", "2026-11-27"),
                (3, "Физика", "Подготовить лабораторную работу № 4", "2026-11-26"),
            ],
        )

        cur.execute(
            "INSERT INTO notifications (message, created_at) VALUES (?, ?)",
            (f"Система инициализирована с seed={SEED_VALUE}", datetime.now().isoformat(timespec="seconds")),
        )

    conn.commit()
    conn.close()


init_db()


class LoginRequest(BaseModel):
    username: str
    password: str


class ScheduleUpdate(BaseModel):
    class_id: Optional[int] = None
    subject: Optional[str] = None
    teacher_id: Optional[int] = None
    room_id: Optional[int] = None
    lesson_date: Optional[str] = None
    lesson_number: Optional[int] = None
    has_substitution: Optional[bool] = None
    replacement_teacher_id: Optional[int] = None
    replacement_room_id: Optional[int] = None


class SubstitutionCreate(BaseModel):
    slot_id: int
    absent_teacher_id: int
    replacement_teacher_id: int
    replacement_room_id: int
    reason: str = "Отсутствие педагога"


class HomeworkCreate(BaseModel):
    class_id: int
    subject: str
    task_text: str
    due_date: str


def _fetch_enriched_slot(cur: sqlite3.Cursor, slot_id: int) -> Optional[dict]:
    row = cur.execute(
        """
        SELECT s.*,
               c.name AS class_name,
               t.full_name AS teacher_name,
               r.number AS room_number,
               rt.full_name AS replacement_teacher_name,
               rr.number AS replacement_room_number
        FROM schedule_slots s
        LEFT JOIN classes c ON c.id = s.class_id
        LEFT JOIN teachers t ON t.id = s.teacher_id
        LEFT JOIN rooms r ON r.id = s.room_id
        LEFT JOIN teachers rt ON rt.id = s.replacement_teacher_id
        LEFT JOIN rooms rr ON rr.id = s.replacement_room_id
        WHERE s.id = ?
        """,
        (slot_id,),
    ).fetchone()
    if not row:
        return None
    data = dict(row)
    data["has_substitution"] = bool(data["has_substitution"])
    return data


@app.get("/")
def root():
    return {"status": "ok", "variant": 4, "group": "ИС-24", "seed": SEED_VALUE}


@app.post("/api/auth/login")
def login(payload: LoginRequest):
    conn = get_conn()
    cur = conn.cursor()
    cur.execute(
        "SELECT id, username, role, full_name FROM users WHERE username = ? AND password = ?",
        (payload.username, payload.password),
    )
    user = cur.fetchone()
    conn.close()
    if not user:
        raise HTTPException(status_code=401, detail="Неверный логин или пароль")
    return {
        "access_token": f"token-{user['username']}-{SEED_VALUE}",
        "token_type": "bearer",
        "user": dict(user),
    }


@app.get("/api/references")
def get_references():
    conn = get_conn()
    cur = conn.cursor()
    teachers = [dict(r) for r in cur.execute("SELECT * FROM teachers").fetchall()]
    rooms = [dict(r) for r in cur.execute("SELECT * FROM rooms").fetchall()]
    classes = [dict(r) for r in cur.execute("SELECT * FROM classes").fetchall()]
    conn.close()
    return {"teachers": teachers, "rooms": rooms, "classes": classes}


@app.get("/api/schedule")
def get_schedule(
    class_id: Optional[int] = None,
    teacher_id: Optional[int] = None,
    lesson_date: Optional[str] = None,
):
    conn = get_conn()
    cur = conn.cursor()
    query = """
        SELECT s.*,
               c.name AS class_name,
               t.full_name AS teacher_name,
               r.number AS room_number,
               rt.full_name AS replacement_teacher_name,
               rr.number AS replacement_room_number
        FROM schedule_slots s
        LEFT JOIN classes c ON c.id = s.class_id
        LEFT JOIN teachers t ON t.id = s.teacher_id
        LEFT JOIN rooms r ON r.id = s.room_id
        LEFT JOIN teachers rt ON rt.id = s.replacement_teacher_id
        LEFT JOIN rooms rr ON rr.id = s.replacement_room_id
        WHERE 1=1
    """
    params = []
    if class_id is not None:
        query += " AND s.class_id = ?"
        params.append(class_id)
    if teacher_id is not None:
        query += " AND (s.teacher_id = ? OR s.replacement_teacher_id = ?)"
        params.extend([teacher_id, teacher_id])
    if lesson_date:
        query += " AND s.lesson_date = ?"
        params.append(lesson_date)
    query += " ORDER BY s.lesson_date, s.lesson_number, s.class_id"

    rows = [dict(r) for r in cur.execute(query, params).fetchall()]
    for r in rows:
        r["has_substitution"] = bool(r["has_substitution"])
    conn.close()
    return rows


@app.put("/api/schedule/{slot_id}")
def update_schedule_slot(
    slot_id: int,
    payload: ScheduleUpdate,
    authorization: Optional[str] = Header(default=None),
):
    conn = get_conn()
    cur = conn.cursor()

    existing = cur.execute("SELECT * FROM schedule_slots WHERE id = ?", (slot_id,)).fetchone()
    if not existing:
        conn.close()
        raise HTTPException(status_code=404, detail="Слот расписания не найден")

    new_class_id = payload.class_id if payload.class_id is not None else existing["class_id"]
    new_subject = payload.subject.strip() if payload.subject is not None else existing["subject"]
    new_teacher_id = payload.teacher_id if payload.teacher_id is not None else existing["teacher_id"]
    new_room_id = payload.room_id if payload.room_id is not None else existing["room_id"]
    new_date = payload.lesson_date.strip() if payload.lesson_date is not None else existing["lesson_date"]
    new_lesson_num = payload.lesson_number if payload.lesson_number is not None else existing["lesson_number"]

    if not new_subject:
        conn.close()
        raise HTTPException(status_code=400, detail="Название предмета не может быть пустым")
    if new_lesson_num < 1:
        conn.close()
        raise HTTPException(status_code=400, detail="Номер урока должен быть больше 0")

    if not cur.execute("SELECT 1 FROM classes WHERE id = ?", (new_class_id,)).fetchone():
        conn.close()
        raise HTTPException(status_code=404, detail="Класс не найден")
    if not cur.execute("SELECT 1 FROM teachers WHERE id = ?", (new_teacher_id,)).fetchone():
        conn.close()
        raise HTTPException(status_code=404, detail="Преподаватель не найден")
    if not cur.execute("SELECT 1 FROM rooms WHERE id = ?", (new_room_id,)).fetchone():
        conn.close()
        raise HTTPException(status_code=404, detail="Кабинет не найден")

    new_rep_teacher_id = (
        payload.replacement_teacher_id
        if payload.replacement_teacher_id is not None
        else existing["replacement_teacher_id"]
    )
    new_rep_room_id = (
        payload.replacement_room_id
        if payload.replacement_room_id is not None
        else existing["replacement_room_id"]
    )
    new_has_sub = (
        1 if payload.has_substitution else 0
    ) if payload.has_substitution is not None else existing["has_substitution"]

    if new_has_sub == 0 and payload.has_substitution is False:
        new_rep_teacher_id = None
        new_rep_room_id = None

    if new_rep_teacher_id is not None and not cur.execute(
        "SELECT 1 FROM teachers WHERE id = ?", (new_rep_teacher_id,)
    ).fetchone():
        conn.close()
        raise HTTPException(status_code=404, detail="Заменяющий преподаватель не найден")
    if new_rep_room_id is not None and not cur.execute(
        "SELECT 1 FROM rooms WHERE id = ?", (new_rep_room_id,)
    ).fetchone():
        conn.close()
        raise HTTPException(status_code=404, detail="Кабинет замены не найден")

    cur.execute(
        """
        UPDATE schedule_slots
        SET class_id = ?,
            subject = ?,
            teacher_id = ?,
            room_id = ?,
            lesson_date = ?,
            lesson_number = ?,
            has_substitution = ?,
            replacement_teacher_id = ?,
            replacement_room_id = ?
        WHERE id = ?
        """,
        (
            new_class_id,
            new_subject,
            new_teacher_id,
            new_room_id,
            new_date,
            new_lesson_num,
            new_has_sub,
            new_rep_teacher_id,
            new_rep_room_id,
            slot_id,
        ),
    )

    now_str = datetime.now().isoformat(timespec="seconds")
    cur.execute(
        "INSERT INTO notifications (message, created_at) VALUES (?, ?)",
        (
            f"Обновлён слот расписания #{slot_id}: {new_subject}, урок {new_lesson_num} ({new_date})",
            now_str,
        ),
    )

    updated_slot = _fetch_enriched_slot(cur, slot_id)
    conn.commit()
    conn.close()
    return updated_slot


@app.get("/api/algorithm/conflicts")
def get_conflicts():
    conn = get_conn()
    cur = conn.cursor()
    slots = [dict(r) for r in cur.execute("SELECT * FROM schedule_slots").fetchall()]
    conn.close()

    conflicts = []
    seen_teacher = {}
    seen_room = {}
    for s in slots:
        eff_teacher = s["replacement_teacher_id"] or s["teacher_id"]
        eff_room = s["replacement_room_id"] or s["room_id"]
        t_key = (s["lesson_date"], s["lesson_number"], eff_teacher)
        r_key = (s["lesson_date"], s["lesson_number"], eff_room)
        if t_key in seen_teacher:
            conflicts.append({"type": "teacher_overlap", "slot_id": s["id"], "with_slot": seen_teacher[t_key]})
        else:
            seen_teacher[t_key] = s["id"]
        if r_key in seen_room:
            conflicts.append({"type": "room_overlap", "slot_id": s["id"], "with_slot": seen_room[r_key]})
        else:
            seen_room[r_key] = s["id"]
    return {"count": len(conflicts), "conflicts": conflicts}


@app.get("/api/algorithm/suggest-replacement/{slot_id}")
def suggest_replacement(slot_id: int):
    conn = get_conn()
    cur = conn.cursor()
    slot = cur.execute("SELECT * FROM schedule_slots WHERE id = ?", (slot_id,)).fetchone()
    if not slot:
        conn.close()
        raise HTTPException(status_code=404, detail="Слот не найден")

    busy_teachers = {
        r[0]
        for r in cur.execute(
            """
            SELECT COALESCE(replacement_teacher_id, teacher_id)
            FROM schedule_slots
            WHERE lesson_date = ? AND lesson_number = ?
            """,
            (slot["lesson_date"], slot["lesson_number"]),
        ).fetchall()
    }
    free_teachers = [
        dict(r)
        for r in cur.execute("SELECT * FROM teachers").fetchall()
        if r["id"] not in busy_teachers
    ]
    rooms = [dict(r) for r in cur.execute("SELECT * FROM rooms").fetchall()]
    conn.close()
    return {
        "slot": dict(slot),
        "available_teachers": free_teachers,
        "available_rooms": rooms,
    }


@app.get("/api/substitutions")
def list_substitutions():
    conn = get_conn()
    cur = conn.cursor()
    rows = [
        dict(r)
        for r in cur.execute(
            """
            SELECT sub.*,
                   s.lesson_date,
                   s.lesson_number,
                   s.subject,
                   c.name AS class_name,
                   t1.full_name AS absent_teacher_name,
                   t2.full_name AS replacement_teacher_name,
                   rm.number AS replacement_room_number
            FROM substitutions sub
            LEFT JOIN schedule_slots s ON s.id = sub.slot_id
            LEFT JOIN classes c ON c.id = s.class_id
            LEFT JOIN teachers t1 ON t1.id = sub.absent_teacher_id
            LEFT JOIN teachers t2 ON t2.id = sub.replacement_teacher_id
            LEFT JOIN rooms rm ON rm.id = sub.replacement_room_id
            ORDER BY sub.id DESC
            """
        ).fetchall()
    ]
    conn.close()
    return rows


@app.post("/api/substitutions")
def create_substitution(payload: SubstitutionCreate, authorization: Optional[str] = Header(default=None)):
    conn = get_conn()
    cur = conn.cursor()

    slot = cur.execute("SELECT * FROM schedule_slots WHERE id = ?", (payload.slot_id,)).fetchone()
    if not slot:
        conn.close()
        raise HTTPException(status_code=404, detail="Слот не найден")

    rep_teacher = cur.execute("SELECT * FROM teachers WHERE id = ?", (payload.replacement_teacher_id,)).fetchone()
    if not rep_teacher:
        conn.close()
        raise HTTPException(status_code=404, detail="Заменяющий педагог не найден")

    rep_room = cur.execute("SELECT * FROM rooms WHERE id = ?", (payload.replacement_room_id,)).fetchone()
    if not rep_room:
        conn.close()
        raise HTTPException(status_code=404, detail="Кабинет не найден")

    now_str = datetime.now().isoformat(timespec="seconds")
    cur.execute(
        """
        INSERT INTO substitutions
        (slot_id, absent_teacher_id, replacement_teacher_id, replacement_room_id, reason, created_at)
        VALUES (?, ?, ?, ?, ?, ?)
        """,
        (
            payload.slot_id,
            payload.absent_teacher_id,
            payload.replacement_teacher_id,
            payload.replacement_room_id,
            payload.reason,
            now_str,
        ),
    )
    sub_id = cur.lastrowid

    cur.execute(
        """
        UPDATE schedule_slots
        SET has_substitution = 1,
            replacement_teacher_id = ?,
            replacement_room_id = ?
        WHERE id = ?
        """,
        (payload.replacement_teacher_id, payload.replacement_room_id, payload.slot_id),
    )

    cur.execute(
        "INSERT INTO notifications (message, created_at) VALUES (?, ?)",
        (
            f"Назначена замена на слот #{payload.slot_id}: {rep_teacher['full_name']}, каб. {rep_room['number']}",
            now_str,
        ),
    )

    conn.commit()
    conn.close()
    return {
        "id": sub_id,
        "slot_id": payload.slot_id,
        "absent_teacher_id": payload.absent_teacher_id,
        "replacement_teacher_id": payload.replacement_teacher_id,
        "replacement_room_id": payload.replacement_room_id,
        "reason": payload.reason,
        "created_at": now_str,
    }


@app.get("/api/notifications")
def get_notifications():
    conn = get_conn()
    rows = [dict(r) for r in conn.execute("SELECT * FROM notifications ORDER BY id DESC").fetchall()]
    conn.close()
    return rows


@app.get("/api/homeworks")
def get_homeworks():
    conn = get_conn()
    rows = [dict(r) for r in conn.execute("SELECT * FROM homeworks ORDER BY id DESC").fetchall()]
    conn.close()
    return rows


@app.post("/api/homeworks")
def add_homework(payload: HomeworkCreate):
    conn = get_conn()
    cur = conn.cursor()
    cur.execute(
        "INSERT INTO homeworks (class_id, subject, task_text, due_date) VALUES (?, ?, ?, ?)",
        (payload.class_id, payload.subject, payload.task_text, payload.due_date),
    )
    hw_id = cur.lastrowid
    conn.commit()
    conn.close()
    return {"id": hw_id, **payload.model_dump()}


@app.get("/api/reports/substitutions.csv")
def export_substitutions_csv():
    rows = list_substitutions()
    buf = io.StringIO()
    writer = csv.writer(buf, delimiter=";")
    writer.writerow(["ID", "Дата", "Урок", "Класс", "Предмет", "Отсутствует", "Заменяет", "Кабинет", "Причина"])
    for r in rows:
        writer.writerow(
            [
                r["id"],
                r["lesson_date"],
                r["lesson_number"],
                r["class_name"],
                r["subject"],
                r["absent_teacher_name"],
                r["replacement_teacher_name"],
                r["replacement_room_number"],
                r["reason"],
            ]
        )
    buf.seek(0)
    return StreamingResponse(
        iter([buf.getvalue().encode("utf-8-sig")]),
        media_type="text/csv",
        headers={"Content-Disposition": "attachment; filename=substitutions_report.csv"},
    )