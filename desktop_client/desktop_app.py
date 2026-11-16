import json
import tkinter as tk
from tkinter import messagebox, ttk, filedialog
import urllib.request
import urllib.error

API_BASE = "http://127.0.0.1:8000"


def api_call(method: str, path: str, data=None, token: str = ""):
    body = json.dumps(data).encode("utf-8") if data is not None else None
    headers = {"Accept": "application/json"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(f"{API_BASE}{path}", data=body, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=8) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, json.loads(raw) if raw.startswith(("{", "[")) else raw
    except urllib.error.HTTPError as e:
        err_text = e.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"HTTP {e.code}: {err_text}")
    except Exception as e:
        raise RuntimeError(f"Ошибка сети: {e}")


class SchoolDesktopApp:
    def __init__(self, root: tk.Tk):
        self.root = root
        self.root.title("Школа: Расписание и замены (ПК-клиент, ИС-24)")
        self.root.geometry("980x600")
        self.token = ""
        self.references = {"teachers": [], "rooms": [], "classes": []}
        self.build_login_ui()

    def build_login_ui(self):
        for w in self.root.winfo_children():
            w.destroy()

        frame = ttk.Frame(self.root, padding=30)
        frame.pack(expand=True)

        ttk.Label(frame, text="Вход в систему расписания", font=("Segoe UI", 14, "bold")).pack(pady=10)

        ttk.Label(frame, text="Логин:").pack(anchor="w")
        self.login_entry = ttk.Entry(frame, width=30)
        self.login_entry.insert(0, "admin")
        self.login_entry.pack(pady=4)

        ttk.Label(frame, text="Пароль:").pack(anchor="w")
        self.pass_entry = ttk.Entry(frame, width=30, show="*")
        self.pass_entry.insert(0, "admin123")
        self.pass_entry.pack(pady=4)

        ttk.Button(frame, text="Войти", command=self.do_login).pack(pady=12)

    def do_login(self):
        try:
            _, res = api_call(
                "POST",
                "/api/auth/login",
                {"username": self.login_entry.get().strip(), "password": self.pass_entry.get().strip()},
            )
            self.token = res["access_token"]
            _, self.references = api_call("GET", "/api/references", token=self.token)
            self.build_main_ui()
        except Exception as e:
            messagebox.showerror("Ошибка входа", str(e))

    def build_main_ui(self):
        for w in self.root.winfo_children():
            w.destroy()

        top = ttk.Frame(self.root, padding=10)
        top.pack(fill="x")

        ttk.Button(top, text="Обновить расписание", command=self.load_schedule).pack(side="left", padx=5)
        ttk.Button(top, text="Назначить замену на выбранный урок", command=self.open_sub_dialog).pack(side="left", padx=5)
        ttk.Button(top, text="Скачать CSV-отчёт замен", command=self.download_csv).pack(side="left", padx=5)
        ttk.Button(top, text="Выйти", command=self.build_login_ui).pack(side="right", padx=5)

        cols = ("id", "date", "lesson", "class", "subject", "teacher", "room", "sub")
        self.tree = ttk.Treeview(self.root, columns=cols, show="headings")
        headers = {
            "id": "ID",
            "date": "Дата",
            "lesson": "Урок",
            "class": "Класс",
            "subject": "Предмет",
            "teacher": "Педагог",
            "room": "Кабинет",
            "sub": "Замена",
        }
        widths = {"id": 50, "date": 100, "lesson": 60, "class": 80, "subject": 140, "teacher": 210, "room": 110, "sub": 200}
        for c in cols:
            self.tree.heading(c, text=headers[c])
            self.tree.column(c, width=widths[c])
        self.tree.pack(fill="both", expand=True, padx=10, pady=10)

        self.load_schedule()

    def load_schedule(self):
        try:
            _, rows = api_call("GET", "/api/schedule", token=self.token)
            for item in self.tree.get_children():
                self.tree.delete(item)
            for r in rows:
                sub_text = (
                    f"ДА -> {r.get('replacement_teacher_name')} (каб. {r.get('replacement_room_number')})"
                    if r.get("has_substitution")
                    else "Нет"
                )
                self.tree.insert(
                    "",
                    "end",
                    values=(
                        r["id"],
                        r["lesson_date"],
                        r["lesson_number"],
                        r["class_name"],
                        r["subject"],
                        r["teacher_name"],
                        r["room_number"],
                        sub_text,
                    ),
                )
        except Exception as e:
            messagebox.showerror("Ошибка загрузки", str(e))

    def open_sub_dialog(self):
        selected = self.tree.selection()
        if not selected:
            messagebox.showwarning("Выбор слота", "Выберите строку урока в таблице.")
            return
        values = self.tree.item(selected[0], "values")
        slot_id = int(values[0])

        try:
            _, info = api_call("GET", f"/api/algorithm/suggest-replacement/{slot_id}", token=self.token)
        except Exception as e:
            messagebox.showerror("Ошибка", str(e))
            return

        win = tk.Toplevel(self.root)
        win.title(f"Замена для слота #{slot_id}")
        win.geometry("420x260")

        teachers = self.references.get("teachers") or info.get("available_teachers") or []
        rooms = info.get("available_rooms") or self.references.get("rooms") or []

        ttk.Label(win, text="Заменяющий педагог:").pack(anchor="w", padx=15, pady=(12, 2))
        t_combo = ttk.Combobox(
            win,
            width=45,
            height=12,
            state="readonly",
            values=[f"{t['id']}: {t['full_name']}" for t in teachers],
        )
        if teachers:
            t_combo.current(0)
        t_combo.pack(padx=15)

        ttk.Label(win, text="Кабинет:").pack(anchor="w", padx=15, pady=(10, 2))
        r_combo = ttk.Combobox(
            win,
            width=45,
            height=12,
            state="readonly",
            values=[f"{r['id']}: {r['number']}" for r in rooms],
        )
        if rooms:
            r_combo.current(0)
        r_combo.pack(padx=15)

        ttk.Label(win, text="Причина:").pack(anchor="w", padx=15, pady=(10, 2))
        reason_entry = ttk.Entry(win, width=48)
        reason_entry.insert(0, "Отсутствие педагога")
        reason_entry.pack(padx=15)

        def submit():
            try:
                rep_t_id = int(t_combo.get().split(":")[0])
                rep_r_id = int(r_combo.get().split(":")[0])
                api_call(
                    "POST",
                    "/api/substitutions",
                    {
                        "slot_id": slot_id,
                        "absent_teacher_id": info["slot"]["teacher_id"],
                        "replacement_teacher_id": rep_t_id,
                        "replacement_room_id": rep_r_id,
                        "reason": reason_entry.get().strip() or "Отсутствие педагога",
                    },
                    token=self.token,
                )
                win.destroy()
                self.load_schedule()
                messagebox.showinfo("Готово", "Замена успешно назначена.")
            except Exception as e:
                messagebox.showerror("Ошибка", str(e))

        ttk.Button(win, text="Сохранить замену", command=submit).pack(pady=15)

    def download_csv(self):
        try:
            _, csv_text = api_call("GET", "/api/reports/substitutions.csv", token=self.token)
            path = filedialog.asksaveasfilename(defaultextension=".csv", initialfile="substitutions_report.csv")
            if path:
                with open(path, "w", encoding="utf-8-sig") as f:
                    f.write(csv_text)
                messagebox.showinfo("Сохранено", f"Отчёт сохранён: {path}")
        except Exception as e:
            messagebox.showerror("Ошибка экспорта", str(e))


if __name__ == "__main__":
    root = tk.Tk()
    SchoolDesktopApp(root)
    root.mainloop()