# Вариант № 4: Школы — Расписание уроков и управление заменами (ИС-24, seed = 240424)

## 1. Бэкенд (FastAPI + SQLite)
```bash
cd backend
pip install -r requirements.txt
python -m uvicorn main:app --host 0.0.0.0 --port 8000
```
- Swagger UI: `http://127.0.0.1:8000/docs`
- Учётные данные: `admin` / `admin123`, `teacher1` / `teacher123`

## 2. ПК-приложение (Tkinter)
```bash
cd desktop_client
python desktop_app.py
```

## 3. Мобильное приложение (Android / Kotlin / Gradle)
- Откройте папку `mobile` в Android Studio.
- В настройках Gradle убедитесь, что выбран `openjdk-17.0.2`.
- Запустите конфигурацию `app` на эмуляторе `Pixel 7` (базовый адрес сервера: `http://10.0.2.2:8000`).
