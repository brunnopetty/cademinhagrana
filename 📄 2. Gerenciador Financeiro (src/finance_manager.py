## 📄 2. Gerenciador Financeiro (src/finance_manager.py)

import json
import os
from datetime import datetime
import flet as ft

class FinanceManager:
    def __init__(self, page: ft.Page):
        self.page = page
        self.data_file = "finance_data.json"
        self.entrada = 0
        self.expenses = []
        self.categorias = ["Cartão", "Contas", "Alimentação", "Lazer", "Outros"]
        self.load_data()
        self.create_ui()

    def create_ui(self):
        """Cria a interface do usuário"""
        self.salary_input = ft.TextField(
            label="Digite seu salário (R$)",
            keyboard_type=ft.KeyboardType.NUMBER,
            on_submit=self.set_salary,
            bgcolor="#2D2D2D",
            color=ft.colors.WHITE
        )

        self.balance_label = ft.Text(
            value=f"Saldo: R$ {self.entrada:.2f}",
            size=24,
            weight=ft.FontWeight.BOLD
        )

        self.add_expense_btn = ft.ElevatedButton(
            "➕ Adicionar Gasto",
            on_click=self.show_expense_dialog,
            bgcolor="#E67E22"
        )

        self.expense_list = ft.ListView(expand=True)

        self.page.add(
            ft.Column([
                self.salary_input,
                self.balance_label,
                ft.Divider(),
                self.add_expense_btn,
                ft.Text("Meus Gastos:", weight=ft.FontWeight.BOLD),
                self.expense_list
            ], spacing=15)
        )

    def set_salary(self, e):
        try:
            self.entrada = float(self.salary_input.value)
            self.update_balance()
            self.save_data()
        except ValueError:
            pass

    def show_expense_dialog(self, e):
        """Mostra diálogo para adicionar gasto"""
        name_input = ft.TextField(label="Nome do gasto")
        value_input = ft.TextField(label="Valor (R$)", keyboard_type=ft.KeyboardType.NUMBER)
        category_dropdown = ft.Dropdown(
            label="Categoria",
            options=[ft.dropdown.Option(c) for c in self.categorias]
        )
        split_input = ft.TextField(
            label="Dividir com quantas pessoas?",
            value="0",
            keyboard_type=ft.KeyboardType.NUMBER
        )

        def save_expense(e):
            try:
                name = name_input.value
                value = float(value_input.value)
                split = int(split_input.value) if split_input.value else 0
                divisor = split + 1  # 1 pessoa = divide por 2
                final_value = value / divisor

                expense_text = f"{name} - R$ {final_value:.2f} {'(dividido)' if split > 0 else ''}"
                self.expenses.append(expense_text)
                self.expense_list.controls.append(ft.Text(expense_text))
                
                self.entrada -= value
                self.update_balance()
                self.save_data()
                
                self.page.dialog.open = False
                self.page.update()
            except ValueError:
                pass

        self.page.dialog = ft.AlertDialog(
            title=ft.Text("Adicionar Gasto"),
            content=ft.Column([
                name_input,
                value_input,
                category_dropdown,
                split_input
            ]),
            actions=[ft.ElevatedButton("Salvar", on_click=save_expense)]
        )
        self.page.dialog.open = True
        self.page.update()

    def update_balance(self):
        self.balance_label.value = f"Saldo: R$ {self.entrada:.2f}"
        self.page.update()

    def save_data(self):
        data = {
            "entrada": self.entrada,
            "expenses": self.expenses,
            "last_update": datetime.now().isoformat()
        }
        with open(self.data_file, "w") as f:
            json.dump(data, f)

    def load_data(self):
        if os.path.exists(self.data_file):
            with open(self.data_file, "r") as f:
                data = json.load(f)
                self.entrada = data.get("entrada", 0)
                self.expenses = data.get("expenses", [])
                for expense in self.expenses:
                    self.expense_list.controls.append(ft.Text(expense))
