import re
import json
import logging
from datetime import datetime
from typing import Union, Optional

# Configuração básica de logging
logging.basicConfig(level=logging.INFO)
logger = logging.getLogger(name)

def format_currency(value: Union[float, str]) -> str:
    """
    Formata um valor numérico para o formato monetário brasileiro.

    Args:
        value (float | str): Valor a ser formatado (pode ser string ou número)

    Returns:
        str: Valor formatado como moeda (ex: 'R$ 1.234,56')

    Exemplos:
        >>> format_currency(1234.56)
        'R$ 1.234,56'
        >>> format_currency('1500.75')
        'R$ 1.500,75'
    """
    try:
        # Converte para float se for string
        numeric_value = float(value) if isinstance(value, str) else value
        
        # Formata usando separadores brasileiros
        formatted = f"{numeric_value:,.2f}"
        parts = formatted.split(".")
        integer_part = parts[0].replace(",", ".")
        decimal_part = parts[1] if len(parts) > 1 else "00"
        
        return f"R$ {integer_part},{decimal_part}"
    
    except (ValueError, TypeError) as e:
        logger.error(f"Erro ao formatar valor monetário: {str(e)}")
        return "R$ 0,00"

def parse_currency(currency_str: str) -> float:
    """
    Converte uma string monetária brasileira para float.

    Args:
        currency_str (str): String formatada (ex: 'R$ 1.234,56')

    Returns:
        float: Valor numérico

    Exemplo:
        >>> parse_currency('R$ 1.234,56')
        1234.56
    """
    try:
        # Remove símbolos e espaços
        cleaned = re.sub(r"[^0-9,]", "", currency_str)
        # Substitui vírgula por ponto para conversão
        return float(cleaned.replace(",", "."))
    except (ValueError, AttributeError) as e:
        logger.error(f"Erro ao converter moeda: {str(e)}")
        return 0.0

def validate_date(date_str: str, date_format: str = "%d/%m/%Y") -> bool:
    """
    Valida se uma string está no formato de data especificado.

    Args:
        date_str (str): Data em formato de string
        date_format (str): Formato esperado (padrão: DD/MM/AAAA)

    Returns:
        bool: True se válido, False caso contrário

    Exemplo:
        >>> validate_date("31/12/2023")
        True
        >>> validate_date("2023-12-31", "%Y-%m-%d")
        True
    """
    try:
        datetime.strptime(date_str, date_format)
        return True
    except ValueError:
        return False

def calcular_divisao(valor_total: float, num_pessoas: int) -> float:
    """
    Calcula o valor individual dividido entre participantes.

    Args:
        valor_total (float): Valor total da despesa
        num_pessoas (int): Número de pessoas (excluindo o usuário)

    Returns:
        float: Valor por pessoa

    Raises:
        ValueError: Se o número de pessoas for negativo

    Exemplo:
        >>> calcular_divisao(1000, 3)
        250.0  # 1000 / (3 + 1)
    """
    if num_pessoas < 0:
        logger.error("Número de pessoas não pode ser negativo")
        raise ValueError("Número de pessoas inválido")
    
    try:
        return valor_total / (num_pessoas + 1)  # +1 inclui o próprio usuário
    except ZeroDivisionError:
        logger.warning("Divisão por zero, retornando valor total")
        return valor_total
    except TypeError as e:
        logger.error(f"Tipo inválido para cálculo: {str(e)}")
        raise

def sanitize_input(text: str, max_length: Optional[int] = 100) -> str:
    """
    Remove caracteres perigosos e limita o tamanho do input.

    Args:
        text (str): Texto a ser sanitizado
        max_length (int, opcional): Tamanho máximo permitido

    Returns:
        str: Texto sanitizado e truncado

    Exemplo:
        >>> sanitize_input("João <script>alert();</script>")
        'João alert'
    """
    # Remove caracteres especiais
    cleaned = re.sub(
        r"[^a-zA-Z0-9áéíóúÁÉÍÓÚâêîôÂÊÎÔãõÃÕçÇ\s\-\_,.]", 
        "", 
        text
    )
    
    # Trunca para o tamanho máximo
    return cleaned.strip()[:max_length] if max_length else cleaned.strip()

def load_config(config_path: str = "config.json") -> dict:
    """
    Carrega configurações de um arquivo JSON.

    Args:
        config_path (str): Caminho para o arquivo de configuração

    Returns:
        dict: Configurações carregadas + padrões

    Configurações padrão:
        {
            "theme": "dark",
            "backup_interval": 24,
            "currency": "BRL"
        }
    """
    default_config = {
        "theme": "dark",
        "backup_interval": 24,
        "currency": "BRL"
    }
    
    try:
        with open(config_path, "r") as f:
            user_config = json.load(f)
            return {default_config, user_config}
    except (FileNotFoundError, json.JSONDecodeError) as e:
        logger.warning(f"Usando configurações padrão: {str(e)}")
        return default_config

def handle_exceptions(func):
    """
    Decorator para tratamento genérico de exceções com logging.

    Args:
        func (callable): Função a ser decorada

    Returns:
        callable: Função decorada

    Exemplo:
        @handle_exceptions
        def funcao_arriscada():
            ...
    """
    def wrapper(*args, **kwargs):
        try:
            return func(*args, **kwargs)
        except Exception as e:
            logger.error(f"Erro em {func.name}: {str(e)}", exc_info=True)
            raise
    return wrapper

# Testes básicos para validação
if name == "main":
    import doctest
    doctest.testmod()
