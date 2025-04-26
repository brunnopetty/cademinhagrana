## 📄 4. Utilitários (src/utils.py)

from datetime import datetime

def format_currency(value: float) -> str:
    """Formata valores para R$"""
    return f"R$ {value:,.2f}".replace(",", "X").replace(".", ",").replace("X", ".")

def reset_monthly_data():
    """Verifica se é dia 1 para resetar os dados"""
    today = datetime.today()
    return today.day == 1
