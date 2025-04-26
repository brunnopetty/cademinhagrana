##📄 1. Arquivo Principal (src/main.py)

import flet as ft
from finance_manager import FinanceManager
from drive_integration import DriveIntegration

def main(page: ft.Page):
    # Configurações da página
    page.title = "Cadê Minha Grana?"
    page.theme_mode = ft.ThemeMode.DARK
    page.vertical_alignment = ft.MainAxisAlignment.START
    page.horizontal_alignment = ft.CrossAxisAlignment.CENTER
    page.padding = 20
    page.bgcolor = "#1E1E1E"

    # Inicializa o gerenciador financeiro
    finance_manager = FinanceManager(page)
    
    # Configura o Google Drive (opcional)
    drive = DriveIntegration(page)
    drive.setup()

    page.update()

if __name__ == "__main__":
    ft.app(target=main)
